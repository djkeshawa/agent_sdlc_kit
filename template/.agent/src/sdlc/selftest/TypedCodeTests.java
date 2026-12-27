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

// Code typed into a command (python3 - <<'EOF', node - <<'EOF') without the workflow: it runs without a question only when the guard sees that it does
// nothing but read and write files it names, none of them a guardrail file or one with credentials.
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
                python();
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
                "import json\nprint(json.load(open('package.json'))['name'], 10/2)")) {
            free("Python", py(code));
        }
        for (String code : List.of(
                "const fs=require('fs');\nconst p='src/a.js';\nlet s=fs.readFileSync(p,'utf8');\ns=s.replace(/a+/g,'b').replace('x',(m)=>m+'y');\nfs.writeFileSync(p,s);\nconsole.log(s.length/2);",
                "const { readFileSync, writeFileSync } = require('node:fs')\nconst sub = (p, a, b) => {\n  const s = readFileSync(p, 'utf8')\n  if (!s.includes(a)) throw new Error(`${p}: ${a}`)\n  writeFileSync(p, s.replace(a, b))\n}\nsub('src/a.js', 'a', 'b')",
                "import fs from 'node:fs';\nimport path from 'path';\nfor (const [f, a] of [['a.js','x'],['b.js','y']]) {\n  const p = path.join('src', f);\n  fs.writeFileSync(p, fs.readFileSync(p, 'utf8').split(a).join(''));\n}",
                "const fs=require('fs');\n['a','b'].forEach((n) => fs.writeFileSync(`src/${n}.js`, 'x'));")) {
            free("JavaScript", js(code));
        }
        String write = py("open('src/a.js','w').write('x')");
        for (String line : List.of("cd src && " + py("open('a.js','w').write('x')"), "set -e\n" + write + "\nnpm test 2>&1 | tail -5", write + "\n" + js("console.log(1)"), "cat > src/c.js <<'EOF'\nx\nEOF\n" + write, "git add -A && git commit -qm 'Add x'\n" + write,
                py("print(1)").replace("'EOF'", "'EOF' 2>&1 | head -3"), write.replace("-I - ", "- "), "git switch -c typed-2\n" + write.replace("-I - ", "- "))) free("in a line", line);
    }

    private static void modules() {
        for (String code : List.of("import os\nos.system('ls')", "import re, subprocess", "import re;import socket", "from os import path", "import os.path", "from pathlib import os", "import pathlib\npathlib.os.system('ls')", "import json\njson.codecs.open('x')", "from json import *",
                "from string import Formatter", "import json.tool", "from io import open", "import shutil\nshutil.copy('a','b')", "import urllib.request", "__import__('os')", "getattr(open,'x')", "vars()", "globals()['x']", "print(__builtins__)", "eval('1')", "exec('1')", "compile('1','','exec')", "breakpoint()",
                "import sys\nsys.modules['os']", "import sys\nsys.path.insert(0,'x')", "''.__class__.__subclasses__()", "type('')", "(lambda: 0).__globals__", "print.__self__", "'{0.__class__}'.format(1)", "'{0.x}'.format_map({})", "class A: pass", "@print\ndef f(): pass", "e=open\ne('x')", "[open][0]('x')",
                "\uff4fpen('src/a.js')", "# coding: utf-7\nprint(1)", "f'{open(\"AGENTS.md\")}'", "f'\\{eval(\"1\")}}}'", "rf'\\{eval(\"1\")}}}'", "x='''a''';import os", "print(1)\fimport os", "if 1: import os", "def eval(x): pass\neval('1')")) asks("a module or a way to one, in Python", py(code));
        for (String code : List.of("require('child_process')", "require('child_'+'process')", "require('http')", "const r=require;r('os')", "import('fs')", "import os from 'os'", "import {writeFileSync as w} from 'fs'\nw('src/a.js','')", "process.exit()", "process.binding('fs')", "globalThis.process", "module.require('os')",
                "eval('1')", "new Function('1')", "[].constructor.constructor('return 1')()", "''['constructor']", "'if'['constructor']", "true['constructor']", "var let='';let['constructor']", "const k='con'+'structor';[][k]", "const {constructor}=''", "const {constructor:c}=''", "const {'\\x63onstructor':c}=''",
                "''.\\u0063onstructor", "({}).__proto__", "Reflect.x", "Object.x", "(function(){return this})()", "fetch('http://a')", "setTimeout('1')", "class A{}", "fs.symlinkSync('a','b')", "fs.renameSync('a','b')", "fs.promises", "const {symlinkSync}=require('fs')", "const w=fs.writeFileSync;w('src/a.js','')", "`${process.exit()}`",
                "console.log`a`", "if(1)/'/.x;process.exit()//'", "x++/'/;process.exit()//'", "<!-- '\nprocess.exit()", "/*\n*/process.exit()", "crypto.x")) asks("a module or a way to one, in JavaScript", js(code));
    }

    private static void names() {
        for (String file : List.of("AGENTS.md", "CLAUDE.md", "./AGENTS.md", "docs/../AGENTS.md", ".agent/sdlc.yml", ".agent/local.env", ".git/hooks/pre-commit", ".git/config", ".githooks/pre-commit", ".claude/settings.json", ".github/hooks/x.json", ".github/workflows/ci.yml", ".codex/config.toml", ".mcp.json", ".env", "src/a.key", ".sdlc/x",
                "x/.claude/settings.json", "~/x", "/etc/x", "/proc/self/environ", "package.json", "a\\\\b")) {
            asks("writes " + file, py("open('" + file + "','w').write('x')"));
            asks("writes " + file, js("fs.writeFileSync('" + file + "','x')"));
        }
        for (String code : List.of("open('\\x41GENTS.md','w')", "open('\\101GENTS.md','w')", "open('\\u0041GENTS.md','w')", "open('\\N{LATIN CAPITAL LETTER A}GENTS.md','w')", "open(b'AGENTS.md','w')", "open('AGENTS' '.md','w')", "open('AGENTS'+'.md','w')", "open(f'AGENTS.{\"md\"}','w')", "x='AGENTS.md'",
                "a='AGENTS'\nb='.md'\nopen(a+b,'w')", "from pathlib import Path\n(Path('.')/'AGENTS'/'..').read_text()", "from pathlib import Path\nPath('.agent').joinpath('x')", "from pathlib import Path\np=Path('.')\nq='.agent'\n(p/q/'sdlc.yml').write_text('')")) asks("names a guardrail file in pieces", py(code));
        for (String code : List.of("fs.writeFileSync('\\x41GENTS.md','')", "fs.writeFileSync('\\AGENTS.md','')", "fs.writeFileSync('AG'+'ENTS.md','')", "fs.writeFileSync(`${'AG'}ENTS.md`,'')", "fs.writeFileSync(path.join('.agent','x'),'')", "fs.writeFileSync(path.join('src','..','AGENTS.md'),'')")) asks("names a guardrail file in pieces", js(code));
    }

    // A file name the guard does not see
    private static void python() {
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

    private static void javascript() {
        String some = "fs.readFileSync('src/a.js','utf8')";
        for (String code : List.of("fs.writeFileSync(X,'')", "fs.writeFileSync(String(1),'')", "fs.writeFileSync(...['a'])", "for (const f of X.split('\\n')) fs.writeFileSync(f,'')", "const [a]=('ok',X);fs.writeFileSync(a,'')", "const [a,b]=['x',,'y'];fs.writeFileSync(b,'')", "const n=['a'],m=n;m.push(X);for(const f of n)fs.writeFileSync(f,'')",
                "const n=['a'];n[0]=X;for(const f of n)fs.writeFileSync(f,'')", "const path={join:()=>X};fs.writeFileSync(path.join('a'),'')", "const f=(p)=>fs.writeFileSync(p,'');f(X)", "const f=(p)=>fs.writeFileSync(p,'');['a'].map(f)", "const o={at:['a']};o.at.forEach((p)=>fs.writeFileSync(p,''))", "let p='a';p+=X;fs.writeFileSync(p,'')",
                "const p='a'\n+X\nfs.writeFileSync(p,'')", "const {length:p}=X;fs.writeFileSync(p,'')")) asks("a file name nobody sees, in JavaScript", js(code.replace("X", some)));
        asks("a read that empties the file", js("fs.readFileSync('package.json',{flag:'w'})"));
        asks("a read that empties the file", js("const o=JSON.parse('{\"flag\":\"w\"}');fs.readFileSync('package.json',o)"));
        free("a read", js("fs.readFileSync('package.json',{encoding:'utf8'})"));
    }

    private static void lines() {
        String write = py("open('src/a.js','w').write('x')");
        for (String line : List.of("python3 - <<EOF\nprint(1)\nEOF", "python3 - <<-'EOF'\nprint(1)\nEOF", "python3 -c 'print(1)'", "node -e 'process.exit()'", "echo 'print(1)' | python3 -", "python3 - < src/a.js", "python3 - 3<<'EOF'\nprint(1)\nEOF", "python3 - <<'EOF' < src/a.js\nprint(1)\nEOF", "python3 - <<'A' <<'EOF'\nprint(1)\nA\nprint(1)\nEOF",
                write.replace("python3", "./python3"), write.replace("python3", "python"), write.replace("-I -", "-i -"), write.replace("-I - ", "-I - x "), "node --import=./x.mjs - <<'EOF'\n1\nEOF", "PYTHONPATH=x " + write, "PATH=.:$PATH\n" + write, "NODE_OPTIONS=x\n" + js("console.log(1)"), "alias python3=sh\n" + write,
                "python3() { sh; }\n" + write, "function node { sh; }\n" + js("console.log(1)"), ". ./x\n" + write, "eval x\n" + write, "printf -v PATH x\n" + write, "sudo " + write, "bash -c \"" + write + "\"", "X=$(" + write + "\n)", "X=$(ls; " + write + "\n)", write + " &", write.replace("'EOF'\n", "'EOF' | sh\n"), write.replace("'EOF'\n", "'EOF' > AGENTS.md\n"),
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
        String write = py("open('src/a.js','w').write('x')"), python = py(READ + "print(s)"), node = js("console.log(1)");
        git(repo, "switch", "-q", "develop");
        asks("a write on a protected branch", write);
        free("a read on a protected branch", python);
        git(repo, "switch", "-q", "typed");
        Ctx.cfg = Config.parse("stack: node\nguard:\n  requireTaskForCodeEdits: false\n");
        for (String line : List.of(write, python, node)) asks("with the workflow", line);
        Ctx.cfg = Config.parse(OFF);
        check("typed code asks where no POSIX shell reads the whole line", Gates.guard(null).shell.check(write, false).kind() != Decision.Kind.ALLOW);
    }
}
