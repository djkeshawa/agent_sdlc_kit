package sdlc.selftest;

import static sdlc.selftest.Asserts.check;
import static sdlc.selftest.TestRepo.commit;
import static sdlc.selftest.TestRepo.git;
import static sdlc.selftest.TestRepo.write;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import sdlc.cli.Hooks;
import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.guard.Decision;
import sdlc.util.Json;
import sdlc.workflow.Gates;

// Python typed into a command (python3 - <<'EOF') without the workflow: it runs without a question only when the guard sees that it does nothing but
// read and write files it names, none of them a guardrail file or one with credentials. JavaScript typed the same way (node - <<'EOF') asks.
final class TypedCodeTests {
    private TypedCodeTests() {}

    private static final String OFF = "stack: node\nworkflow:\n  enabled: false\n", READ = "s=open('src/a.js').read()\n";

    static void run() throws IOException {
        if (java.io.File.separatorChar != '/') return; // a POSIX shell reads the line
        Config before = Ctx.cfg;
        try {
            TestRepo.run(repos -> {
                Path repo = repos.temp("sdlc-typed");
                git(repo, "init", "-q", "-b", "develop");
                write(repo, ".gitignore", ".sdlc/\n");
                write(repo, ".agent/sdlc.yml", OFF);
                write(repo, "src/a.js", "a\n");
                write(repo, "src/b.js", "b\n");
                write(repo, "tools/p.sh", "echo p\n");
                commit(repo, "Start");
                git(repo, "switch", "-q", "-c", "typed");
                Ctx.init(repo);
                works();
                modules();
                names();
                fileNames();
                keywords();
                otherText();
                edits();
                javascript();
                lines();
                folder(repo);
                kept(repo);
                elsewhere(repo);
            });
        } finally {
            Ctx.cfg = before;
        }
    }

    private static Decision bash(String line) {
        return Gates.guard(null).shell.check(line, true);
    }

    private static String py(String code) {
        return "python3 -I - <<'EOF'\n" + code + "\nEOF";
    }

    private static String js(String code) {
        return "node - <<'EOF'\n" + code + "\nEOF";
    }

    private static void free(String what, String line) {
        Decision d = bash(line);
        check("typed code runs without a question: " + what + ": " + line + ": " + d.reason(), d.kind() == Decision.Kind.ALLOW);
    }

    private static void asks(String what, String line) {
        check("typed code still asks: " + what + ": " + line, bash(line).kind() != Decision.Kind.ALLOW);
    }

    private static void works() {
        for (String code : List.of(
                "import re\np='src/a.js'\ns=open(p).read()\nassert 'a' in s\ns=re.sub(r'a+',lambda m: m.group(0)+'b',s)\nopen(p,'w').write(s)",
                "def sub(p,a,b,n=1):\n    s=open(p).read(); assert s.count(a)==n,(p,a)\n    open(p,'w').write(s.replace(a,b))\nsub('src/a.js','a','b')\nsub('src/b.js','x','y',n=2)",
                "def sub(p,a):\n    open(p,'w').write(a)\np='src/a.js'\nsub(p,'x')",
                "from pathlib import Path\nroot=Path('src')\nfor n in ('a','b'):\n    f=root/f'{n}.js'\n    f.write_text(f.read_text().replace('a','b'))",
                "edits={'src/a.js':[('a','b')]}\nfor f, all in edits.items():\n    s=open(f).read()\n    for a,b in all: s=s.replace(a,b)\n    open(f,'w').write(s)".replace("all", "es"),
                "with open('src/a.js') as f: lines=f.readlines()\nlines.insert(0,'x')\nlines[1]='y'\nwith open('src/a.js','w',encoding='utf-8') as f: f.writelines(lines)",
                "open('src/new.js','w').write('process.env.X, e.key, <b> > x, rm -rf /, $(x)')",
                "from pathlib import Path\np='src/a.js'\np=Path(p)\np.write_text(p.read_text())",
                "from pathlib import Path\ndef f(p):\n    p=Path(p)\n    p.write_text(p.read_text())\nf('src/a.js')",
                "from pathlib import Path\nroot=Path('./src/')\nopen(f'{root}/a.js','w').write('x')",
                "from pathlib import Path\nn=len(Path('src/a.js').read_text())\nprint(n/1024/1024, len('ab')*100/len('abc'))",
                "import json\nprint(json.load(open('package.json'))['name'], 10/2)")) {
            free("Python", py(code));
        }
        String write = py("open('src/a.js','w').write('x')");
        for (String line : List.of("cd src && " + py("open('a.js','w').write('x')"), "set -e\n" + write + "\nnpm test 2>&1 | tail -5", write + "\n" + py("print(1)"), "cat > src/c.js <<'EOF'\nx\nEOF\n" + write, "git add -A && git commit -qm 'Add x'\n" + write,
                py("print(1)").replace("'EOF'", "'EOF' 2>&1 | head -3"), write.replace("-I - ", "- "), "git switch -c typed-2\n" + write.replace("-I - ", "- "))) free("in a line", line);
    }

    private static void modules() {
        for (String code : List.of("import os\nos.system('ls')", "import re, subprocess", "import re;import socket", "from os import path", "import os.path", "from pathlib import os", "import pathlib\npathlib.os.system('ls')", "import json\njson.codecs.open('x')", "from json import *",
                "from string import Formatter", "import json.tool", "from io import open", "import shutil\nshutil.copy('a','b')", "import urllib.request", "__import__('os')", "getattr(open,'x')", "vars()", "globals()['x']", "print(__builtins__)", "eval('1')", "exec('1')", "compile('1','','exec')", "breakpoint()",
                "import sys\nsys.modules['os']", "import sys\nsys.path.insert(0,'x')", "''.__class__.__subclasses__()", "type('')", "(lambda: 0).__globals__", "print.__self__", "'{0.__class__}'.format(1)", "'{0.x}'.format_map({})", "class A: pass", "@print\ndef f(): pass", "e=open\ne('x')", "[open][0]('x')",
                "\uff4fpen('src/a.js')", "# coding: utf-7\nprint(1)", "f'{open(\"AGENTS.md\")}'", "f'\\{eval(\"1\")}}}'", "rf'\\{eval(\"1\")}}}'", "x='''a''';import os", "print(1)\fimport os", "if 1: import os", "def eval(x): pass\neval('1')")) asks("a module or a way to one, in Python", py(code));
    }

    private static void names() {
        for (String file : List.of("AGENTS.md", "CLAUDE.md", "./AGENTS.md", "docs/../AGENTS.md", ".agent/sdlc.yml", ".agent/local.env", ".git/hooks/pre-commit", ".git/config", ".githooks/pre-commit", ".claude/settings.json", ".github/hooks/x.json", ".github/workflows/ci.yml", ".codex/config.toml", ".mcp.json", ".env", "src/a.key", ".sdlc/x",
                "x/.claude/settings.json", "~/x", "/etc/x", "/proc/self/environ", "package.json", "a\\\\b")) {
            asks("writes " + file, py("open('" + file + "','w').write('x')"));
        }
        for (String code : List.of("open('\\x41GENTS.md','w')", "open('\\101GENTS.md','w')", "open('\\u0041GENTS.md','w')", "open('\\N{LATIN CAPITAL LETTER A}GENTS.md','w')", "open(b'AGENTS.md','w')", "open('AGENTS' '.md','w')", "open('AGENTS'+'.md','w')", "open(f'AGENTS.{\"md\"}','w')", "x='AGENTS.md'",
                "a='AGENTS'\nb='.md'\nopen(a+b,'w')", "from pathlib import Path\n(Path('.')/'AGENTS'/'..').read_text()", "from pathlib import Path\nPath('.agent').joinpath('x')", "from pathlib import Path\np=Path('.')\nq='.agent'\n(p/q/'sdlc.yml').write_text('')")) asks("names a guardrail file in pieces", py(code));
    }

    // A file name the guard does not see
    private static void fileNames() {
        String some = "open('src/a.js').read()";
        for (String code : List.of("open(X)", "open(chr(65)+'x','w')", "open('dm.STNEGA'[::-1],'w')", "open('AGENTS_md'.replace('_','.'),'w')", "open('agents.md'.upper(),'w')", "open('%s.md'%'AGENTS','w')", "open('.'.join(['AGENTS','md']),'w')", "import sys\nopen(sys.argv[1])", "open(input(),'w')", "for l in open('src/a.js'): open(l,'w')",
                "for c in 'ab': open(c,'w')", "open('a' if 1 else X,'w')", "open('a' or 'b')", "open(('a','b')[0])", "p='a'\np+=X\nopen(p)", "p='a'\np=p+'b'\nopen(p)", "a,p='x',X\nopen(p)", "a,*p='x',X\nopen(p)", "with open('src/a.js') as p: open(p)", "[open(p) for p in X]", "def f(p): open(p)\nf(X)", "def f(p='a'): open(p)\ng=f\ng(X)",
                "def f(p): open(p)\nlist(map(f,X))", "def f(p): open(p)\nf(*X)", "def f(q,p): open(p)\nf(p=X,q='a')", "def f(x,g,p): open(p)\nf('a',lambda q,r: 0,X)", "n=['a']\nn.append(X)\nfor f in n: open(f)", "n=['a']\nm=n\nm.append(X)\nfor f in n: open(f)", "n=['a']\nn[0]=X\nfor f in n: open(f)", "n=m=['a']\nm+=[X]\nfor f in n: open(f)",
                "n=['a']\ndef a(l): l.append(X)\na(n)\nfor f in n: open(f)", "d={'a':1}\nd[X]=1\nfor f in d: open(f)", "n=[['a']]\nfor q in n: q.append(X)\nfor q in n:\n for f in q: open(f)", "n=['a',X]\ndel n[0]\nf,=n\nopen(f)", "def str(x): return X\nopen(str('a'),'w')", "open('a',opener=print)", "open(*['a','w'])", "open(**{'file':'x'})",
                "from pathlib import Path\nPath('src/a.js').replace('src/c.js')", "from pathlib import Path\nPath('src/a.js').replace('src/c.js',)", "from pathlib import Path\nPath('src/a.js').copy('c',preserve_metadata=True)", "from pathlib import Path\nf=Path('src/a.js').replace\nf('c')", "from pathlib import Path\nPath('src/a.js').unlink()", "from pathlib import Path\nP=Path",
                "from pathlib import Path\nfor p in Path('.').rglob('*'): p.write_text('')", "from pathlib import Path\n(Path('src')/X).write_text('')", "from pathlib import Path\n(X/Path('b')).write_text('')", "from pathlib import Path\np=Path('.')\np/=X", "from pathlib import Path\ndef Path(x): return X\nopen(Path('a'))", "from pathlib import Path\nPath('src/a.js').symlink_to('b')")) {
            asks("a file name nobody sees, in Python", py(code.replace("X", some)));
        }
        asks("a mode nobody sees counts as writing", py("m='w'\nopen('package.json',m)"));
    }

    // A word that is a keyword in one place and a name in another, and [ ( . judged by the word before them
    private static void keywords() {
        for (String code : List.of("match={'a':'b'}\nprint(match['a'])", "f = lambda match: match['__class__']\nprint(f({'__class__':1}))",
                "from pathlib import Path\nmatch=Path('src')\ncase='a.js'\n(match/case).write_text('x')")) free("a name that is a keyword elsewhere; [ gives a key", py(code));
        for (String code : List.of("match open('src/a.js'):\n case _: pass", "case x:\n  pass", "type T = int", "type=print\ntype('')", "case=[].__class__", "match=print.__self__", "print (open)", "not(open('AGENTS.md','w'))",
                "x = 1 in{'a':open}", "x = 1 is(eval)", "lambda: (open('AGENTS.md','w'))", "def match(p): open(p,'w')\nmatch(open('src/a.js').read())", "def _(p): open(p,'w')\n_(open('src/a.js').read())",
                "from pathlib import Path\nmatch=open('src/a.js').read()\n(match[0]/Path('b')).write_text('')", "from pathlib import Path\n_=[Path('src')]\n(_[0]/'a.js').write_text('')", "x = in'a'", "a = async")) {
            asks("a word that is a keyword or a name", py(code));
        }
    }

    // What Python makes of a value is not the text the program wrote
    private static void otherText() {
        for (String code : List.of("('AGENTS%cmd' % 46 / Path('.')).write_text('x')", "(('AG'+'ENTS.md') * 1 / Path('.')).write_text('x')", "(('AG'+'ENTS.md') * +1 / Path('.')).write_text('x')", "('AGENTS%cmd' % 46 ** 1 / Path('.')).write_text('x')",
                "__name__=__name__\n(__name__/Path('.')/'x').write_text('')", "open(__name__+'x','w')\n__name__='src/a'", "for __name__ in []: pass\nopen(__name__,'w')",
                "open(str(Path('AG/.'))+'ENTS.md','w')", "p=Path('AG/')\nopen(f'{p}ENTS.md','w')", "p='AG/'\np=Path(p)\nopen(f'{p}ENTS.md','w')", "p='AG/'\nq=Path(p)\np=q\nopen(f'{p}ENTS.md','w')",
                "p=Path('CL','.')\nopen(f'{p}AUDE.md','w')", "open('.ag'+str(Path('.')/'ent/')+'/sdlc.yml','w')", "open(str(Path(''))+'agent/sdlc.yml','w')", "open(str(b'x'),'w')", "open(f\"{b'x'}\",'w')")) {
            asks("a file name Python writes another way", py("from pathlib import Path\n" + code));
        }
    }

    // Ordinary edits of a JSON file, with the file named in a list too
    private static void edits() {
        String each = "import json\nfiles=['src/a.js','src/b.js']\nfor p in files:\n    d=json.load(open(p))\n    CHANGE\n    json.dump(d, open(p,'w'))";
        for (String change : List.of("d['k'] += 1", "del d['k']", "del d['k'], d['j']", "d['a'] = d.pop('b')")) free("an edit of a JSON file", py(each.replace("CHANGE", change)));
        for (String code : List.of("n=['src/b.js','src/a.js']\ndel n[0]\nf,=n\nopen(f,'w')", "n=['src/b.js','src/a.js']\nm=n\ndel m[0]\nf,=n\nopen(f,'w')", "n=['src/b.js','src/a.js']\ndel(n[0])\nf,=n\nopen(f,'w')",
                "n=['src/b.js','src/a.js']\nd={'a':n}\ndel d['a'][0]\nf,=n\nopen(f,'w')")) asks("a list that lost a name", py(code));
    }

    // Typed JavaScript asks in every form, with the workflow on or off
    private static void javascript() {
        List<String> lines = new java.util.ArrayList<>();
        for (String code : List.of("for (let x = Array.of['constructor']('return 1')();;) { break }", "for (const x of['constructor']) {}", "Array.of['constructor']('return process')().exit()", "[].constructor.constructor('return 1')()",
                "console.log(1)", "require('child_process').execSync('id')", "process.exit()", "eval('1')", "globalThis['process']", "const fs=require('fs');fs.writeFileSync('src/a.js','x')", "const fs=require('fs');fs.writeFileSync('AGENTS.md','x')")) {
            lines.add(js(code));
        }
        String one = js("console.log(1)");
        for (String form : List.of("node - <<EOF", "node - <<-'EOF'", "node <<'EOF'", "node <<EOF", "node -- - <<'EOF'", "nodejs - <<'EOF'", "cd src && node - <<'EOF'")) lines.add(one.replace("node - <<'EOF'", form));
        lines.addAll(List.of("echo 'console.log(1)' | node", "node - < src/a.js", py("print(1)") + "\n" + one, one + "\n" + py("print(1)")));
        Config off = Ctx.cfg;
        for (String workflow : List.of(OFF, "stack: node\nguard:\n  requireTaskForCodeEdits: false\n")) {
            Ctx.cfg = Config.parse(workflow);
            for (String line : lines) asks("JavaScript, workflow " + (Ctx.cfg.workflow() ? "on" : "off"), line);
        }
        Ctx.cfg = off;
    }

    private static void lines() {
        String write = py("open('src/a.js','w').write('x')");
        for (String line : List.of("python3 - <<EOF\nprint(1)\nEOF", "python3 - <<-'EOF'\nprint(1)\nEOF", "python3 -c 'print(1)'", "node -e 'process.exit()'", "echo 'print(1)' | python3 -", "python3 - < src/a.js", "python3 - 3<<'EOF'\nprint(1)\nEOF", "python3 - <<'EOF' < src/a.js\nprint(1)\nEOF", "python3 - <<'A' <<'EOF'\nprint(1)\nA\nprint(1)\nEOF",
                write.replace("python3", "./python3"), write.replace("python3", "python"), write.replace("-I -", "-i -"), write.replace("-I - ", "-I - x "), "PYTHONPATH=x " + write, "PATH=.:$PATH\n" + write, "NODE_OPTIONS=x\n" + write, "alias python3=sh\n" + write,
                "python3() { sh; }\n" + write, ". ./x\n" + write, "eval x\n" + write, "printf -v PATH x\n" + write, "sudo " + write, "bash -c \"" + write + "\"", "X=$(" + write + "\n)", "X=$(ls; " + write + "\n)", write + " &", write.replace("'EOF'\n", "'EOF' | sh\n"), write.replace("'EOF'\n", "'EOF' > AGENTS.md\n"),
                write + "\r\nrm x\nEOF", write.replace("\nEOF", "\n EOF\nrm x\nEOF"), "cd nowhere\n" + write, "cd src; cd ..\n" + write, "false && cd docs\n" + write, "ln -s /etc q\n" + py("open('q/x','w').write('x')"), "mv q z\n" + write, "cp -a q z\n" + write, "A=1 ln -s /etc q\n" + write, "timeout 5 ln -s /etc q\n" + write, "git apply x.patch\n" + write, "git checkout other\n" + write, "A=1 cd src\n" + write,
                write + "\ngit push --force", py("print(1)") + "\nbash <<'EOF'\nprint(1)\nrm -rf /\nEOF", py("open('tools/p.sh','w').write('x')") + "\nsh tools/p.sh", py("open('n.sh','w').write('x')") + "\nsh n.sh")) asks("the line around it", line);
        free("the script itself, unchanged", "sh tools/p.sh");
    }

    // Without -I Python takes a module from the folder it runs in
    private static void folder(Path repo) throws IOException {
        String code = "python3 - <<'EOF'\nimport re\nEOF";
        free("no such file there", code);
        for (String before : List.of("cp src/a.js re.py", "echo x > re.py", "sed 's/a/b/w re.py' src/a.js", "git checkout other -- re.py")) asks("a file made before it", before + "\n" + code);
        asks("a file it writes", "python3 - <<'EOF'\nopen('enum.py','w').write('x')\nimport re\nEOF");
        write(repo, "stringprep.py", "print(1)\n");
        Decision d = bash("python3 - <<'EOF'\n'a'.encode('idna')\nEOF");
        check("typed code still asks where a file nobody reviewed could stand in for a module, and says what runs: " + d.reason(), d.kind() == Decision.Kind.ASK && d.reason().contains("stringprep.py") && d.reason().contains("python3 -I - <<'EOF'"));
        free("with -I no module comes from there", code.replace("python3 -", "python3 -I -"));
        Files.delete(repo.resolve("stringprep.py"));
    }

    private static void kept(Path repo) throws IOException {
        String code = "open('src/a.js','w').write('kept')\n";
        PrintStream out = System.out;
        System.setOut(new PrintStream(PrintStream.nullOutputStream(), true, StandardCharsets.UTF_8));
        try {
            Hooks.run("pre-tool-use", Json.write(Map.of("cwd", repo.toString(), "session_id", "s1", "tool_name", "Bash", "tool_input", Map.of("command", "python3 -I - <<'EOF'\n" + code + "EOF"))), sdlc.cli.HookFormat.of("claude"), null);
        } finally {
            System.setOut(out);
        }
        Path log = repo.resolve(".sdlc/logs/scratch-runs.jsonl"), copies = repo.resolve(".sdlc/logs/scratch");
        List<String> texts = new java.util.ArrayList<>();
        if (Files.isDirectory(copies)) for (Path p : sdlc.util.Fs.children(copies)) texts.add(Files.readString(p));
        check("typed code: a copy of what runs is kept, with a line in the log: " + texts, texts.contains(code) && Files.isRegularFile(log) && Files.readString(log).contains("typed-1.py"));
        asks("too long to keep", py("open('src/a.js','w').write('" + "x".repeat(600 * 1024) + "')"));
    }

    private static void elsewhere(Path repo) throws IOException {
        String write = py("open('src/a.js','w').write('x')"), python = py(READ + "print(s)");
        git(repo, "switch", "-q", "develop");
        asks("a write on a protected branch", write);
        free("a read on a protected branch", python);
        git(repo, "switch", "-q", "typed");
        Ctx.cfg = Config.parse("stack: node\nguard:\n  requireTaskForCodeEdits: false\n");
        for (String line : List.of(write, python)) asks("with the workflow", line);
        Ctx.cfg = Config.parse(OFF);
        check("typed code asks where no POSIX shell reads the whole line", Gates.guard(null).shell.check(write, false).kind() != Decision.Kind.ALLOW);
    }
}
