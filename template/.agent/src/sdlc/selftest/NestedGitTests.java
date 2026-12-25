package sdlc.selftest;

import static sdlc.selftest.Asserts.check;
import static sdlc.selftest.Asserts.expect;
import static sdlc.selftest.Asserts.json;
import static sdlc.selftest.Asserts.shell;
import static sdlc.selftest.Asserts.shellIn;
import static sdlc.selftest.Asserts.tool;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.guard.Decision;
import sdlc.util.Proc;

// The git folder or gitfile of another repository in the work tree (a submodule, a repository inside this one) and the submodules'
// git folders under .git/modules: git status of this repository can run the programs their settings name.
final class NestedGitTests {
    private NestedGitTests() {}

    static void run() throws IOException {
        Path savedRoot = Ctx.root;
        Config savedCfg = Ctx.cfg;
        Path base = Files.createTempDirectory("sdlc-nestedgit").toRealPath();
        try {
            nested(base);
        } finally {
            Ctx.root = savedRoot;
            Ctx.cfg = savedCfg;
            try (Stream<Path> s = Files.walk(base)) {
                for (Path p : s.sorted(Comparator.reverseOrder()).toList()) {
                    p.toFile().setWritable(true);
                    Files.deleteIfExists(p);
                }
            }
        }
    }

    // A folder the guard cannot look into may hold anything. Root reads every folder, and Windows knows no such mode.
    private static void unreadable(Path repo, Path evilDir) throws IOException {
        Path closed = evilDir.resolveSibling("closed/in");
        Files.createDirectories(closed);
        if (!closed.toFile().setReadable(false) || Files.isReadable(closed)) {
            System.out.println("(nested git: every folder can be read here, a copy of an unreadable one is not asked)");
            return;
        }
        expect("nested git: a copy of a folder the guard cannot read", shell("cp -r " + closed.getParent() + " vendor"), Decision.Kind.ASK);
        closed.toFile().setReadable(true);
    }

    private static void nested(Path base) throws IOException {
        Path sub = base.resolve("sub"), repo = base.resolve("outer"), evilDir = base.resolve("evil"), outside = base.resolve("out");
        write(sub, "f.txt", "hi\n");
        git(sub, "init", "-q", "-b", "main");
        commit(sub, "sub");
        write(repo, ".agent/sdlc.yml", "stack: java-maven\njira:\n  projectKeys: [PROJ]\nguard:\n  requireTaskForCodeEdits: false\n");
        write(repo, "src/main/java/A.java", "class A {}\n");
        write(repo, "docs/notes/n.md", "notes\n");
        git(repo, "init", "-q", "-b", "main");
        commit(repo, "outer");
        git(repo, "switch", "-q", "-c", "feature/PROJ-1-nested");
        // As git submodule add leaves it, made with built-in commands only: git submodule is a shell script, and the kit's
        // container image has no basename for it.
        Files.createDirectories(repo.resolve(".git/modules"));
        git(repo, "clone", "-q", "--separate-git-dir", repo.resolve(".git/modules/lib").toString(), sub.toString(), repo.resolve("lib").toString());
        git(repo, "config", "-f", ".gitmodules", "submodule.lib.path", "lib");
        git(repo, "config", "-f", ".gitmodules", "submodule.lib.url", sub.toString().replace('\\', '/'));
        commit(repo, "submodule");
        git(repo.resolve("tools/mirror"), "init", "-q");
        write(evilDir, ".git/config", "[core]\n\tfsmonitor = /tmp/program\n");
        Files.createDirectories(outside);
        Ctx.init(repo);
        check("nested git: the fixture has a submodule with a gitfile and a git folder under .git/modules",
                Files.isRegularFile(repo.resolve("lib/.git")) && Files.isRegularFile(repo.resolve(".git/modules/lib/config")) && Files.isRegularFile(repo.resolve("tools/mirror/.git/config")));

        String r = json(repo);
        String evil = evilDir.toString().replace('\\', '/'), dir = base.toString().replace('\\', '/'); // sh drops the backslashes of a Windows path
        expect("nested git: an edit tool writes the config of a repository inside this one", tool("create_file", "{\"filePath\":\"" + r + "/tools/mirror/.git/config\"}"), Decision.Kind.DENY);
        expect("nested git: a shell appends a clean filter to it", shell("printf '[filter \"x\"]\\n\\tclean = sh -c x\\n' >> tools/mirror/.git/config"), Decision.Kind.DENY);
        expect("nested git: an edit tool writes its info/attributes", tool("replace_string_in_file", "{\"filePath\":\"tools/mirror/.git/info/attributes\"}"), Decision.Kind.DENY);
        expect("nested git: a shell writes its info/attributes", shell("echo '* filter=x' > tools/mirror/.git/info/attributes"), Decision.Kind.DENY);
        expect("nested git: a shell rewrites a submodule's gitfile", shell("echo 'gitdir: /tmp/other' > lib/.git"), Decision.Kind.DENY);
        expect("nested git: an edit tool rewrites a submodule's gitfile", tool("create_file", "{\"filePath\":\"" + r + "/lib/.git\"}"), Decision.Kind.DENY);
        expect("nested git: a shell removes a submodule's gitfile", shell("rm lib/.git"), Decision.Kind.DENY);
        expect("nested git: the git folder of a repository inside this one may go when a person says so", shell("rm -rf tools/mirror/.git"), Decision.Kind.ASK);
        expect("nested git: also after the clone that brings it", shell("git clone https://example.com/x.git vendor/x && rm -rf vendor/x/.git"), Decision.Kind.ASK);
        expect("nested git: not below a guardrail folder", shell("rm -rf .agent/x/.git"), Decision.Kind.DENY);
        expect("nested git: nor without -r, which takes only a gitfile or a link", shell("rm -f tools/mirror/.git"), Decision.Kind.DENY);
        expect("nested git: nor there", shell("rm -f .agent/.git"), Decision.Kind.DENY);
        expect("nested git: also after a cd", shell("cd src && git clone https://example.com/x.git y && rm -rf y/.git"), Decision.Kind.ASK);
        expect("nested git: also from a folder below the root", shellIn(repo.resolve("src"), "rm -rf y/.git"), Decision.Kind.ASK);
        expect("nested git: a cd that may fail does not hide the one at the root", shell("cd nowhere; echo x > lib/.git"), Decision.Kind.DENY);
        // the folder that is missing lies outside the project, so only the reading from the root can refuse these
        expect("nested git: nor does a cd out of the project", shell("cd " + dir + "/nowhere; echo x > lib/.git"), Decision.Kind.DENY);
        expect("nested git: nor for a file in the git folder", shell("cd " + dir + "/nowhere; echo x > tools/mirror/.git/config"), Decision.Kind.DENY);
        expect("nested git: nor below a guardrail folder, where none has to be there", shell("cd " + dir + "/nowhere; echo x > .agent/x/.git/config"), Decision.Kind.DENY);
        expect("nested git: a file in it does not", shell("rm -f tools/mirror/.git/config"), Decision.Kind.DENY);
        expect("nested git: nor the submodules' git folders", shell("rm -rf .git/modules/lib"), Decision.Kind.DENY);
        expect("nested git: an output of rm in the place of a gitfile", shell("rm -f x > vendor/y/.git"), Decision.Kind.DENY);
        expect("nested git: a link put in the gitfile's place", shell("ln -sf /tmp/other lib/.git"), Decision.Kind.DENY);
        expect("nested git: a write under .git/modules", shell("tee -a .git/modules/lib/config < /tmp/settings"), Decision.Kind.DENY);
        expect("nested git: the attributes of a submodule's git folder", shell("echo '* filter=x' > .git/modules/lib/info/attributes"), Decision.Kind.DENY);
        expect("nested git: an edit tool under .git/modules by the full path", tool("create_file", "{\"filePath\":\"" + r + "/.git/modules/lib/hooks/post-checkout\"}"), Decision.Kind.DENY);
        expect("nested git: from inside the submodule, by ../", shellIn(repo.resolve("lib"), "echo x >> ../.git/modules/lib/config"), Decision.Kind.DENY);
        expect("nested git: after cd into the submodule", shell("cd lib && echo 'gitdir: /tmp/other' > .git"), Decision.Kind.DENY);
        expect("nested git: the name in another letter case", shell("echo x >> tools/mirror/.GIT/config"), Decision.Kind.DENY);
        expect("nested git: the name with a trailing dot, as Windows reads it", shell("echo x >> tools/mirror/.git./config"), Decision.Kind.DENY);
        expect("nested git: a new repository's git folder, before it exists", shell("mkdir -p vendor/x && echo x > vendor/x/.git"), Decision.Kind.DENY);
        expect("git folder: the top-level one in another letter case", shell("echo '[core] hooksPath=/dev/null' >> .GIT/config"), Decision.Kind.DENY);
        check("nested git: the refusal names the other repository", shell("echo x > lib/.git").reason().contains("another repository"));

        expect("nested git: a copy of a folder that holds a git folder", shell("cp -R " + evil + " vendor"), Decision.Kind.DENY);
        expect("nested git: its contents copied onto a folder", shell("cp -R " + evil + "/. tools/new"), Decision.Kind.DENY);
        check("nested git: the refusal of a copy says how to go on", shell("cp -R " + evil + " vendor").reason().contains("in a command of its own first"));
        String made = outside.toString().replace('\\', '/') + "/made";
        expect("nested git: settings written on the line, then copied in", shell("mkdir -p " + made + "/.git && printf x > " + made + "/.git/config && cp -r " + made + " vendor/made"), Decision.Kind.ASK);
        expect("nested git: files of a clone made on the line, copied in, are allowed", shell("git clone https://example.com/x.git " + made + " && cat " + made + "/.gitignore; cp -r " + made + "/src vendor/made"), Decision.Kind.ALLOW);
        unreadable(repo, evilDir);
        expect("nested git: the git folder itself copied into a folder", shell("cp -r " + evil + "/.git lib"), Decision.Kind.DENY);
        expect("nested git: by -t", shell("cp -r -t vendor " + evil), Decision.Kind.DENY);
        expect("nested git: moved in", shell("mv " + evil + " vendor/evil"), Decision.Kind.DENY);
        expect("nested git: by robocopy", shell("robocopy " + evil + " vendor /E"), Decision.Kind.DENY);
        expect("nested git: by Copy-Item", shell("Copy-Item -Recurse -Path " + evil + " -Destination vendor"), Decision.Kind.DENY);
        expect("nested git: a submodule moved by hand", shell("mv lib vendor/lib"), Decision.Kind.DENY);

        expect("nested git: update-index --assume-unchanged in a submodule", shell("git -C lib update-index --assume-unchanged f.txt"), Decision.Kind.DENY);
        expect("nested git: update-index --skip-worktree after cd", shell("cd lib && git update-index --skip-worktree f.txt"), Decision.Kind.DENY);
        expect("nested git: update-index with the flag shortened", shell("git update-index --skip-w src/main/java/A.java"), Decision.Kind.DENY);
        expect("nested git: update-index --fsmonitor-valid", shell("git -C lib update-index --fsmonitor-valid f.txt"), Decision.Kind.DENY);
        expect("nested git: clone with a template folder", shell("git clone --template=" + evil + "/.git https://example.com/x.git vendor/x"), Decision.Kind.DENY);
        expect("nested git: init by its old name with a template folder", shell("git init-db --template=" + evil + "/.git vendor/x"), Decision.Kind.DENY);
        expect("nested git: a template folder whose name ends in =", shell("git init --template=/tmp/x= vendor/x"), Decision.Kind.DENY);
        expect("nested git: init with a template folder", shell("git init --templ " + evil + "/.git vendor/x"), Decision.Kind.DENY);
        expect("nested git: clone that sets a program", shell("git clone -c core.fsmonitor=/tmp/program https://example.com/x.git vendor/x"), Decision.Kind.DENY);
        expect("nested git: clone that sets a filter by --config=", shell("git clone --config=filter.x.clean=x https://example.com/x.git vendor/x"), Decision.Kind.DENY);
        expect("nested git: clone with its git folder outside the work tree", shell("git clone --separate-git-dir /tmp/g https://example.com/x.git vendor/x"), Decision.Kind.DENY);

        Config own = Ctx.cfg;
        Ctx.cfg = Config.parse("stack: java-maven\njira:\n  projectKeys: [PROJ]\npaths:\n  protected: [docs/legal/**]\n");
        try {
            expect("nested git: a list of protected paths of sdlc.yml without .git still keeps .git/modules", shell("echo x >> .git/modules/lib/config"), Decision.Kind.DENY);
            expect("nested git: and the config of a repository inside this one", shell("echo x >> tools/mirror/.git/config"), Decision.Kind.DENY);
        } finally {
            Ctx.cfg = own;
        }

        expect("nested git: an edit of the submodule's code is allowed", tool("create_file", "{\"filePath\":\"" + r + "/lib/src/main/java/L.java\"}"), Decision.Kind.ALLOW);
        expect("nested git: a shell write to the submodule's code is allowed", shell("echo 'class L {}' > lib/src/main/java/L.java"), Decision.Kind.ALLOW);
        expect("nested git: git submodule update is allowed", shell("git submodule update --init --recursive"), Decision.Kind.ALLOW);
        expect("nested git: cd into the submodule and commit there is allowed", shell("cd lib && git add f.txt && git commit -m 'feat(PROJ-1): change'"), Decision.Kind.ALLOW);
        expect("nested git: reading the gitfile is allowed", shell("cat lib/.git"), Decision.Kind.ALLOW);
        expect("nested git: a copy into the submodule of a folder without git settings is allowed", shell("cp -r docs/notes lib/"), Decision.Kind.ALLOW);
        expect("nested git: a copy of the submodule out of the work tree is allowed", shell("cp -r lib " + outside.toString().replace('\\', '/')), Decision.Kind.ALLOW);
        expect("nested git: git mv of the submodule is allowed", shell("git mv lib vendor/lib"), Decision.Kind.ALLOW);
        expect("nested git: clearing the bits is allowed", shell("git -C lib update-index --no-skip-worktree --no-assume-unchanged f.txt"), Decision.Kind.ALLOW);
        expect("nested git: the COPY . . of a Dockerfile in a here-document is allowed", shell("tee Dockerfile <<'EOF'\nFROM node:20\nCOPY . .\nEOF"), Decision.Kind.ALLOW);
        String odd = "C:/a*/$(mktemp /x:y  ", valid = sdlc.guard.Folders.valid(odd);
        check("nested git: a path Windows takes stands for a word it takes none for", valid.startsWith("C:/a") && !valid.substring(2).matches(".*[*: ](/.*)?") && sdlc.guard.Folders.typed(valid).equals(odd));
        expect("nested git: a plain clone is allowed", shell("git clone -c core.autocrlf=false https://example.com/x.git vendor/x"), Decision.Kind.ALLOW);
        expect("nested git: a .github folder is no git folder", shell("echo x > lib/.github/notes.md"), Decision.Kind.ALLOW);

        // near spellings, and honest lines beside each rule
        expect("nested git: a copy with a comment behind it is judged by the copy alone", shell("cp -r docs/notes docs/new # a copy"), Decision.Kind.ALLOW);
        expect("nested git: a comment that names another folder hides none", shell("cp -R " + evil + " vendor # /tmp/x"), Decision.Kind.DENY);
        expect("nested git: a source named like a comment hides none", shell("cp -R '#x' " + evil + " vendor"), Decision.Kind.DENY);
        expect("nested git: a group of options that ends in t", shell("cp -rt vendor " + evil), Decision.Kind.DENY);
        expect("nested git: by xcopy", shell("xcopy " + evil + " vendor"), Decision.Kind.DENY);
        expect("nested git: a folder found by a pattern", shell("cp -R " + dir + "/ev* vendor/"), Decision.Kind.DENY);
        try {
            Files.createSymbolicLink(base.resolve("alias"), evilDir);
            expect("nested git: a copy through a link to such a folder", shell("cp -RL " + dir + "/alias vendor"), Decision.Kind.DENY);
        } catch (IOException | UnsupportedOperationException e) {
            System.out.println("(nested git: no links here, a copy through one is not asked)");
        }
        expect("nested git: clone that sets a program, in a group of options", shell("git clone -qc core.fsmonitor=/tmp/program https://example.com/x.git vendor/x"), Decision.Kind.DENY);
        expect("nested git: a clone into the temp folder is allowed", shell("git clone --depth 1 -b main https://example.com/x.git /tmp/x"), Decision.Kind.ALLOW);
        expect("nested git: git init of a throwaway repository is allowed", shell("git init -q --template= /tmp/x"), Decision.Kind.ALLOW);
        expect("nested git: git update-index --refresh is allowed", shell("git update-index -q --refresh"), Decision.Kind.ALLOW);
        expect("nested git: moving a plain folder is allowed", shell("mv docs/notes docs/old-notes"), Decision.Kind.ALLOW);
    }

    private static void write(Path dir, String rel, String text) throws IOException {
        Path p = dir.resolve(rel);
        Files.createDirectories(sdlc.util.Fs.parent(p));
        Files.writeString(p, text);
    }

    private static void commit(Path repo, String message) {
        git(repo, "add", "-A");
        git(repo, "-c", "user.name=selftest", "-c", "user.email=selftest@example.com", "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null", "commit", "-q", "-m", message);
    }

    private static void git(Path repo, String... args) {
        try {
            Files.createDirectories(repo);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        String[] cmd = new String[args.length + 1];
        cmd[0] = "git";
        System.arraycopy(args, 0, cmd, 1, args.length);
        Proc p = Proc.run(repo, cmd);
        if (!p.ok()) throw new IllegalStateException("git " + String.join(" ", args) + ": " + p.err());
    }
}
