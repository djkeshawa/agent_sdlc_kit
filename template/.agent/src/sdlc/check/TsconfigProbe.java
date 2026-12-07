package sdlc.check;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.regex.Pattern;

import sdlc.core.Ctx;
import sdlc.mandate.Mandate;
import sdlc.util.Json;
import sdlc.util.Proc;

// The tsconfig.json chain of each folder the start read one for: which file tsconfck takes and what it extends is decided when Vite transforms a
// TypeScript file in the test runs, by what each tree holds then (an extends of "./base" takes base.js before base.json, the change may add either).
// After the start and before any test runs, the check measures each chain, with Vite's own transformWithEsbuild on an empty stand-in in each folder,
// in a process of its own: in the working folder and in every tree the check runs a test in, as the test runs have it. For each root and folder
// the process gives ok or tsconfck's code, and what it resolved and read: paths and hashes, never what a file holds. What a root resolved and read
// of its own (outside node_modules) is compared with what the code before the change did: a tree that reads a chain otherwise makes obligation 2
// unknown. Where the working folder reads one otherwise (node_modules of its own, files that git does not track, a link of node_modules into it),
// the same stand-ins are read once more on the code before the change with the working folder's node_modules on the way of the chain, and the two
// compared: the same, silent; else unknown.
public final class TsconfigProbe {
    private TsconfigProbe() {}

    // A folder of the copy whose chain the start read, the project it was read in, and Vite's real path there.
    record Folder(String project, String folder, String vite) {}

    // How the check runs the probe; the self tests put a stand-in here.
    public interface Prober {
        Proc probe(Path cwd, Path hooks, Path script, Map<String, String> env, int timeoutSeconds);
    }

    public static volatile Prober prober = TsconfigProbe::node;

    static final String HEADER = "sdlc-tsconfig-probe 1";

    // The codes of tsconfck with which a chain fails in the test runs as it does in the stand-in: a file that is no JSON or could not be read, an
    // extends that resolves to nothing, extends that go round.
    private static final List<String> FAILS = List.of("PARSE_FILE", "EXTENDS_RESOLVE", "EXTENDS_CIRCULAR");

    private static final Pattern RESULT = Pattern.compile("O (\\d+) (\\d+) (ok|fail [A-Z_?]{1,40})");

    private static final Pattern RECORD = Pattern.compile("([VH]) (\\d{1,6}) (\\d{1,6}) (.+)");

    private static final Pattern HASH = Pattern.compile("[0-9a-f]{64}|![A-Z_]{0,40}|\\?");

    private static final long MAX_BYTES = 10L * 1024 * 1024;

    // Node runs this before the probe (--import): the start's refusals, every module it loads written down and refused but for the probe itself
    // and a file of an installed package outside the check's trees, and none at all once the stand-ins are read; and the record.
    static final String HOOKS = """
            // sdlc check: the probe of the tsconfig.json chains loads only installed packages, and nothing once it reads the stand-ins
            """ + VitestStart.IMPORTS + """
            import { createHash } from 'node:crypto';
            const to = @LOADED@, script = @SCRIPT@, trees = @TREES@;
            """ + VitestStart.REFUSALS + """
            // While the probe reads a stand-in, each resolution of a createRequire (the file it was made for, a hash of what it was asked for,
            // the file it gave or null) and each file read through fs.readFile, with a hash of what it read: paths and hashes, never what a file holds.
            const RECORD = Symbol.for('sdlc-check.record'), PROBING = Symbol.for('sdlc-check.probing');
            let resolving = 0;
            const hashOf = (data) => createHash('sha256').update(typeof data === 'string' ? data : Buffer.from(data)).digest('hex');
            const pathOf = (p) => {
              if (p instanceof URL) p = p.href;
              else if (Buffer.isBuffer(p)) p = p.toString();
              if (typeof p !== 'string') return undefined;
              if (p.startsWith('file:')) {
                try { p = toPath(p); } catch { return undefined; }
              }
              return resolvePath(p);
            };
            const createRequire = nodeModuleObject.createRequire;
            nodeModuleObject.createRequire = keep(function (from) {
              const req = createRequire.call(this, from), resolve = req.resolve, file = pathOf(from);
              req.resolve = keep(function (request, ...rest) {
                const record = globalThis[RECORD], asked = hashOf(String(request));
                resolving++;
                try {
                  const r = resolve.call(this, request, ...rest);
                  if (record && file !== undefined) record.resolves.push([file, asked, r]);
                  return r;
                } catch (e) {
                  if (record && file !== undefined) record.resolves.push([file, asked, null]);
                  throw e;
                } finally {
                  resolving--;
                }
              }, resolve);
              return req;
            }, createRequire);
            const reading = (p) => {
              const record = globalThis[RECORD], file = record ? pathOf(p) : undefined;
              if (file === undefined) return undefined;
              const entry = [file, '?'];
              record.reads.push(entry);
              return entry;
            };
            const gave = (entry, data) => { if (entry) entry[1] = hashOf(data); };
            const missed = (entry, e) => { if (entry) entry[1] = '!' + String(e && e.code).replace(/[^A-Z_]/g, '').slice(0, 40); };
            const readFile = fsObject.promises.readFile;
            fsObject.promises.readFile = keep(async function (p, ...rest) {
              const entry = reading(p);
              try {
                const data = await readFile.call(this, p, ...rest);
                gave(entry, data);
                return data;
              } catch (e) {
                missed(entry, e);
                throw e;
              }
            }, readFile);
            const readFileSync = fsObject.readFileSync;
            fsObject.readFileSync = keep(function (p, ...rest) {
              const entry = reading(p);
              try {
                const data = readFileSync.call(this, p, ...rest);
                gave(entry, data);
                return data;
              } catch (e) {
                missed(entry, e);
                throw e;
              }
            }, readFileSync);
            const readFileBack = fsObject.readFile;
            fsObject.readFile = keep(function (p, ...rest) {
              const entry = reading(p), at = rest.findLastIndex((a) => typeof a === 'function');
              if (at >= 0) {
                const done = rest[at];
                rest[at] = function (e, data) {
                  if (e) missed(entry, e);
                  else gave(entry, data);
                  return done.call(this, e, data);
                };
              }
              return readFileBack.call(this, p, ...rest);
            }, readFileBack);
            """ + VitestStart.INSPECTOR + """
            // A module loads only before the stand-ins are read, and only the probe itself or a file of an installed package outside the check's
            // trees; while they are read Node resolves only for createRequire, and loads nothing.
            const under = (p, root) => p === root || p.startsWith(root + sep);
            const check = (url, what) => {
              if (typeof url !== 'string' || !url.startsWith('file:')) return;
              let p = toPath(url);
              try { p = real(p); } catch {}
              if (!globalThis[PROBING] && (p === script || (p.split(sep).includes('node_modules') && !trees.some((t) => under(p, t))))) return;
              append(to, 'X ' + quote(p) + '\\n');
              throw new Error('sdlc check: the probe may not ' + what + ' ' + p);
            };
            nodeModule.registerHooks({
              resolve(specifier, context, next) {
                const r = next(specifier, context);
                if (!(globalThis[PROBING] && resolving > 0)) check(r.url, 'load');
                return r;
              },
              load(url, context, next) {
                if (globalThis[PROBING]) {
                  append(to, 'X ' + quote(String(url).slice(0, 300)) + '\\n');
                  throw new Error('sdlc check: the probe may not load ' + url + ' while it reads the stand-ins');
                }
                check(url, 'load');
                return next(url, context);
              },
            });
            append(to, 'sdlc-tsconfig-probe 1\\n');
            """;

    // The probe: Vite as the start found it, one transform of a .js file of its own folder first (esbuild's service starts; no tsconfig.json is
    // read for it), then an empty stand-in in each folder of each root, one after the other, in the same order each time; for each only ok or
    // tsconfck's code, and what it resolved and read. tsconfck keeps what it read once for the process: a file that two roots reach is read once.
    static final String SCRIPT = """
            // sdlc check: Vite's transformWithEsbuild on an empty stand-in in each folder of a tsconfig.json chain, in each root
            import { appendFileSync, writeFileSync } from 'node:fs';
            import { join } from 'node:path';
            import { pathToFileURL } from 'node:url';
            const to = @LOADED@, resultTo = @RESULT@, viteAt = @VITE@, roots = @ROOTS@, folders = @FOLDERS@;
            const RECORD = Symbol.for('sdlc-check.record'), PROBING = Symbol.for('sdlc-check.probing'), quote = JSON.stringify;
            const vite = await import(pathToFileURL(viteAt).href);
            if (typeof vite.transformWithEsbuild !== 'function') process.exit(3);
            try {
              await vite.transformWithEsbuild('', join(process.cwd(), 'sdlc-check-warm-up.js'));
            } catch {}
            appendFileSync(to, 'S "probe"\\n');
            globalThis[PROBING] = true;
            const code = (e) => (e && typeof e.code === 'string' && /^[A-Z][A-Z_]{0,39}$/.test(e.code) ? e.code : '?');
            const out = ['sdlc-tsconfig-probe 1'];
            for (let i = 0; i < roots.length; i++) {
              for (let j = 0; j < folders.length; j++) {
                const record = { resolves: [], reads: [] };
                globalThis[RECORD] = record;
                let said = 'ok';
                try {
                  await vite.transformWithEsbuild('', join(roots[i], folders[j], 'sdlc-check-stand-in.ts'));
                } catch (e) {
                  said = 'fail ' + code(e);
                }
                globalThis[RECORD] = undefined;
                out.push('O ' + i + ' ' + j + ' ' + said);
                for (const r of record.resolves) out.push('V ' + i + ' ' + j + ' ' + quote(r));
                for (const r of record.reads) out.push('H ' + i + ' ' + j + ' ' + quote(r));
              }
            }
            out.push('E');
            writeFileSync(resultTo, out.join('\\n') + '\\n');
            process.exit(0);
            """;

    public static String hooks(Path loaded, Path script, List<Path> trees) {
        return filled(HOOKS, Map.of("LOADED", js(loaded), "SCRIPT", js(script), "TREES", Json.write(new ArrayList<Object>(trees.stream().map(Path::toString).toList()))));
    }

    public static String script(Path loaded, Path result, String vite, List<Path> roots, List<String> folders) {
        return filled(SCRIPT, Map.of("LOADED", js(loaded), "RESULT", js(result), "VITE", Json.quote(vite), "ROOTS", Json.write(new ArrayList<Object>(roots.stream()
                .map(Path::toString).toList())), "FOLDERS", Json.write(new ArrayList<Object>(folders))));
    }

    private static String js(Path p) {
        return Json.quote(p.toString());
    }

    private static String filled(String text, Map<String, String> literals) {
        return Pattern.compile("@([A-Z]+)@").matcher(text).replaceAll(m -> java.util.regex.Matcher.quoteReplacement(literals.get(m.group(1))));
    }

    // The trees the check runs a test in, each made now, before any test runs, so that each is measured before its first run; by what a user knows them as.
    static Map<String, Path> trees(Mandate m, List<Runner> runners, Sides sides) {
        Map<String, Path> trees = new LinkedHashMap<>();
        trees.put("the code after the change", sides.head().dir);
        trees.put("the code before the change with the change's support files", sides.base().dir);
        trees.put("the code before the change", sides.old().dir);
        if (!m.mustStayTrue().isEmpty()) {
            trees.put("the code before the change with the tests that must stay true as the change has them",
                    sides.truths(m.mustStayTrue().stream().map(Mandate.Truth::test).distinct().toList()).dir);
        }
        for (Runner r : runners) if (r instanceof Runners.Vitest) trees.put("the code after the change with its tests as they were before it", sides.oldTests(r).dir);
        return trees;
    }

    private static final String OLD = "the code before the change";
    private static final String HOW = "Vite reads the tsconfig.json of this folder, and what it extends, only when it transforms TypeScript in the test runs";

    // What makes obligation 2 unknown, one line for each folder; none where every root reads each chain as the code before the change does.
    static List<String> measure(List<Folder> found, Mandate m, Change change, List<Runner> runners, Sides sides, int timeout) {
        List<String> unknown = new ArrayList<>();
        Map<String, Path> trees = trees(m, runners, sides);
        List<Path> all = new ArrayList<>(trees.values());
        List<String> labels = new ArrayList<>(trees.keySet());
        int old = 1 + labels.indexOf(OLD);
        Path work = VitestStart.Reading.real(Ctx.root.toString()), pure = sides.old().dir;
        Map<String, List<Folder>> byProject = new TreeMap<>();
        for (Folder f : found) byProject.computeIfAbsent(f.project(), k -> new ArrayList<>()).add(f);
        for (Map.Entry<String, List<Folder>> e : byProject.entrySet()) {
            String project = e.getKey(), vite = e.getValue().get(0).vite();
            List<String> folders = new ArrayList<>(new TreeSet<>(e.getValue().stream().map(Folder::folder).toList()));
            String cannot = null;
            if (vite == null || !Path.of(vite).isAbsolute() || !VitestStart.Reading.installed(Path.of(vite))) cannot = "Vite's own file is not one of an installed package";
            List<Path> roots = new ArrayList<>(List.of(work));
            for (Path tree : all) {
                if (cannot == null && Runners.Vitest.dependencies(tree, project) == null) cannot = "the node_modules of the test runs cannot be given to " + tree;
                roots.add(tree);
            }
            Run first = cannot != null ? null : run(roots, folders, vite, all, timeout);
            if (first != null && first.why != null) cannot = first.why;
            if (cannot != null) {
                for (String f : folders) unknown.add(cannot(f, cannot));
                continue;
            }
            List<Integer> otherwise = new ArrayList<>();
            for (int j = 0; j < folders.size(); j++) {
                String f = folders.get(j), odd = null, differs = null;
                for (int i = 0; i < roots.size() && odd == null; i++) {
                    String s = first.results.get(i + " " + j);
                    if (!s.equals("ok") && !fails(s)) odd = "in " + (i == 0 ? "the working folder" : labels.get(i - 1)) + " Vite failed on it in another way ("
                            + s.substring("fail ".length()) + ")";
                }
                if (odd != null) {
                    unknown.add(cannot(f, odd));
                    continue;
                }
                List<String> before = canon(first, old, j, roots.get(old), work);
                for (int i = 1; i < roots.size() && differs == null; i++) {
                    if (i != old && !canon(first, i, j, roots.get(i), work).equals(before)) differs = labels.get(i - 1) + " as in the code before the change: "
                            + how(first.results.get(i + " " + j), first.results.get(old + " " + j));
                }
                if (differs != null) unknown.add(where(f) + " (" + HOW + "; the tsconfig.json chain of this folder is not read the same in " + differs + ")");
                else if (!canon(first, 0, j, work, work).equals(before)) otherwise.add(j);
            }
            if (otherwise.isEmpty()) continue;
            Run second = base(first, folders, vite, all, work, pure, change, timeout);
            for (int j : otherwise) {
                String f = folders.get(j);
                if (second.why != null) unknown.add(cannot(f, second.why));
                else if (!canon(second, 0, j, pure, work).equals(canon(first, 0, j, work, work))) unknown.add(where(f) + " (" + HOW + "; the tsconfig.json chain of this "
                        + "folder is not read the same in the working folder, which a test run reaches where a link of node_modules leads into it, as in the code before the "
                        + "change with the working folder's node_modules and its files that git does not track: " + how(first.results.get("0 " + j), second.results.get("0 " + j))
                        + ")");
            }
        }
        return unknown;
    }

    private static String cannot(String folder, String why) {
        return where(folder) + " (" + HOW + ", and the check could not measure how the test runs read it: " + why + ")";
    }

    // How a root reads a chain otherwise than the code before the change: with another result, or the same with other files.
    private static String how(String there, String before) {
        return there.equals(before) ? "Vite resolves or reads other files there, or files that hold other things" : "there " + said(there) + ", before the change " + said(before);
    }

    private static String said(String result) {
        return result.equals("ok") ? "Vite reads it without failing" : "Vite fails on it (" + result.substring("fail ".length()) + ")";
    }

    private static String where(String folder) {
        return folder.isEmpty() ? "the top folder" : sdlc.util.SafeOut.clean(folder);
    }

    private static boolean fails(String said) {
        return said.startsWith("fail ") && FAILS.contains(said.substring("fail ".length()));
    }

    // The base view: the code before the change (the tree the start ran in), with the working folder's node_modules in each folder at or above a
    // file that the working folder's pass resolved from, made as the start makes its own, and with each file that pass read and git tracks neither
    // before nor after the change (a generated one) copied in; read with the same stand-ins in the same order, then taken down, so the tree is as it
    // was. The pass, or why there is none.
    private static Run base(Run first, List<String> folders, String vite, List<Path> trees, Path work, Path pure, Change change, int timeout) {
        Set<String> dirs = new TreeSet<>();
        List<String> copies = new ArrayList<>();
        for (Map.Entry<String, List<List<Object>>> e : first.resolves.entrySet()) {
            if (!e.getKey().startsWith("0 ")) continue;
            for (List<Object> r : e.getValue()) {
                String rel = inWork(work, (String) r.get(0));
                if (rel == null) continue;
                List<String> parts = new ArrayList<>(List.of(rel.split("/")));
                int nm = parts.indexOf("node_modules");
                parts = nm >= 0 ? parts.subList(0, nm) : parts.subList(0, parts.size() - 1);
                for (int n = parts.size(); n >= 0; n--) dirs.add(String.join("/", parts.subList(0, n)));
            }
        }
        for (Map.Entry<String, List<List<Object>>> e : first.reads.entrySet()) {
            if (!e.getKey().startsWith("0 ")) continue;
            for (List<Object> r : e.getValue()) {
                String rel = inWork(work, (String) r.get(0));
                if (rel != null && !VitestStart.Reading.installed(Path.of(rel)) && !copies.contains(rel) && MandateVerdict.blobAt(change.base, rel) == null
                        && MandateVerdict.blobAt(change.head, rel) == null && Files.isRegularFile(work.resolve(rel), LinkOption.NOFOLLOW_LINKS)) copies.add(rel);
            }
        }
        Run none = new Run();
        List<Path> placed = new ArrayList<>();
        try (VitestStart.View view = new VitestStart.View(pure)) {
            String no = view.at(dirs);
            if (no != null) {
                none.why = "the code before the change could not be given the working folder's node_modules (" + no + ")";
                return none;
            }
            for (String rel : copies) {
                Path to = pure.resolve(rel).normalize();
                if (!to.startsWith(pure) || Files.exists(to, LinkOption.NOFOLLOW_LINKS)) continue;
                List<Path> made = new ArrayList<>();
                for (Path d = to.getParent(); d != null && !Files.exists(d, LinkOption.NOFOLLOW_LINKS); d = d.getParent()) made.add(0, d);
                Path at = made.isEmpty() ? to.getParent() : made.get(0).getParent();
                if (at == null || !VitestStart.Reading.real(at.toString()).equals(at)) {
                    none.why = "a file the working folder read, which git does not track, would be put in the code before the change through a link: " + rel;
                    return none;
                }
                for (Path d : made) {
                    Files.createDirectory(d);
                    placed.add(d);
                }
                Files.copy(work.resolve(rel), to, LinkOption.NOFOLLOW_LINKS);
                placed.add(to);
            }
            Run second = run(List.of(pure), folders, vite, trees, timeout);
            if (second.why != null) second.why = "on the code before the change with the working folder's node_modules " + second.why;
            return second;
        } catch (IOException | RuntimeException e) {
            none.why = "the code before the change could not be read with the working folder's node_modules (" + e.getMessage() + ")";
            return none;
        } finally {
            for (int i = placed.size() - 1; i >= 0; i--) {
                try {
                    Files.deleteIfExists(placed.get(i));
                } catch (IOException e) {
                    System.err.println("[sdlc] could not remove " + placed.get(i) + ": " + e.getMessage());
                }
            }
        }
    }

    // The path of a file of the working folder as the repository names it, or null.
    private static String inWork(Path work, String file) {
        Path p = Path.of(file).normalize();
        return p.isAbsolute() && p.startsWith(work) && !p.equals(work) ? work.relativize(p).toString().replace('\\', '/') : null;
    }

    // What a root read of a folder's chain, as it can be compared with what another root read: its result, and each resolution from a file of its
    // own and each read of a file of its own, outside node_modules, by its place in the root. A file outside the root, or of an installed package,
    // is the same file for every root of a pass, and tsconfck reads it once for the pass, for whichever root reaches it first: it is left out. The
    // file a resolution gave: of the root, or of an installed package of the working folder, by its place there; one of the working folder outside
    // node_modules marked as such; any other as it is.
    static List<String> canon(Run r, int root, int folder, Path own, Path work) {
        Path real = VitestStart.Reading.real(own.toString());
        Function<Object, String> mine = o -> {
            String rel = o instanceof String s ? under(s, own, real) : null;
            return rel == null || VitestStart.Reading.installed(Path.of(rel)) ? null : "@" + rel;
        };
        Function<Object, String> at = o -> {
            if (!(o instanceof String s)) return "-";
            String rel = under(s, own, real);
            if (rel != null) return "@" + rel;
            rel = under(s, work, work);
            if (rel != null) return VitestStart.Reading.installed(Path.of(rel)) ? "@" + rel : "!" + rel;
            return Path.of(s).normalize().toString();
        };
        String key = root + " " + folder;
        List<String> out = new ArrayList<>();
        for (List<Object> v : r.resolves.getOrDefault(key, List.of())) {
            String from = mine.apply(v.get(0));
            if (from != null) out.add("V " + from + " " + v.get(1) + " " + at.apply(v.get(2)));
        }
        for (List<Object> h : r.reads.getOrDefault(key, List.of())) {
            String file = mine.apply(h.get(0));
            if (file != null) out.add("H " + file + " " + h.get(1));
        }
        out.sort(null);
        out.add(0, "O " + r.results.get(key));
        return out;
    }

    // What each root reads of the chains of these folders, as the check compares it, the working folder being work (for the self tests).
    public static List<List<String>> records(List<Path> roots, List<String> folders, String vite, Path work, int timeout) {
        Run r = run(roots, folders, vite, roots, timeout);
        if (r.why != null) throw new IllegalStateException(r.why);
        List<List<String>> out = new ArrayList<>();
        for (int i = 0; i < roots.size(); i++) {
            List<String> root = new ArrayList<>();
            for (int j = 0; j < folders.size(); j++) root.addAll(canon(r, i, j, roots.get(i), work));
            out.add(root);
        }
        return out;
    }

    // A path under a root (as given, or its real path), as the root names it; or null.
    private static String under(String file, Path root, Path real) {
        Path p = Path.of(file).normalize();
        Path from = p.startsWith(root) ? root : p.startsWith(real) ? real : null;
        return from == null ? null : from.relativize(p).toString().replace('\\', '/');
    }

    // A pass: for each root and folder ("root folder"), the result, and what it resolved and read; or why there is none.
    static final class Run {
        String why;
        final Map<String, String> results = new LinkedHashMap<>();
        final Map<String, List<List<Object>>> resolves = new LinkedHashMap<>(), reads = new LinkedHashMap<>();
    }

    private static Run run(List<Path> roots, List<String> folders, String vite, List<Path> trees, int timeout) {
        Run run = new Run();
        Path tmp = null, cwd = null, temp = null;
        try {
            tmp = Files.createTempDirectory("sdlc-tsconfig-probe").toRealPath();
            cwd = Files.createTempDirectory("sdlc-tsconfig-cwd").toRealPath();
            temp = Files.createTempDirectory("sdlc-tsconfig-tmp").toRealPath();
            Path hooks = tmp.resolve("hooks.mjs"), script = tmp.resolve("probe.mjs"), loaded = tmp.resolve("loaded.txt"), result = tmp.resolve("result.txt");
            Files.writeString(hooks, hooks(loaded, script, trees));
            Files.writeString(script, script(loaded, result, vite, roots, folders));
            Map<String, String> env = Map.of("CI", "1", "ESBUILD_WORKER_THREADS", "0", "TMPDIR", temp.toString(), "TMP", temp.toString(), "TEMP", temp.toString());
            Proc p = prober.probe(cwd, hooks, script, env, timeout);
            String no = loaded(loaded);
            if (no == null && p.code() == 124) no = "did not end within " + timeout + " seconds";
            if (no == null && p.code() != 0) no = "ended with exit " + p.code();
            if (no == null) no = read(result, run, roots.size(), folders.size());
            run.why = no == null ? null : "the probe " + no;
        } catch (IOException | RuntimeException e) {
            run.why = "the probe could not be started or read (" + e.getMessage() + ")";
        } finally {
            for (Path d : java.util.Arrays.asList(tmp, cwd, temp)) if (d != null) Runners.deleteTree(d);
        }
        return run;
    }

    // Why the list of what the probe loaded says it is not to be believed, or null.
    private static String loaded(Path list) throws IOException {
        if (!Files.isRegularFile(list, LinkOption.NOFOLLOW_LINKS)) return "wrote no list of what it loaded (the check's hook did not load)";
        if (Files.size(list) > MAX_BYTES) return "wrote a list of what it loaded that is larger than " + (MAX_BYTES >> 20) + " MB";
        List<String> lines = Files.readAllLines(list);
        if (lines.isEmpty() || !lines.get(0).equals(HEADER)) return "wrote a list of what it loaded that does not start as the check's hook starts it";
        for (String line : lines.subList(1, lines.size())) {
            Object said = line.length() > 2 && line.charAt(1) == ' ' ? quiet(line.substring(2)) : null;
            if (!(said instanceof String what)) return "wrote a line in its list of what it loaded that cannot be read";
            switch (line.charAt(0)) {
                case 'X' -> {
                    return "was to load " + sdlc.util.SafeOut.clean(what) + ", which the check does not let it load (only an installed package, before it reads the stand-ins)";
                }
                case 'P' -> {
                    return "was to start " + sdlc.util.SafeOut.clean(what) + ", which the check refused";
                }
                case 'B' -> {
                    return "asked for Node's internal binding " + sdlc.util.SafeOut.clean(what) + ", which the check refused";
                }
                case 'S' -> {
                    if (!what.equals("probe")) return "wrote a line in its list of what it loaded that cannot be read";
                }
                default -> {
                    return "wrote a line in its list of what it loaded that cannot be read";
                }
            }
        }
        return null;
    }

    private static Object quiet(String json) {
        try {
            return Json.parseStrict(json);
        } catch (RuntimeException e) {
            return null;
        }
    }

    // The probe's result read into the run: why it is none, or null.
    private static String read(Path result, Run run, int roots, int folders) throws IOException {
        if (!Files.isRegularFile(result, LinkOption.NOFOLLOW_LINKS)) return "wrote no result";
        if (Files.size(result) > MAX_BYTES) return "wrote a result larger than " + (MAX_BYTES >> 20) + " MB";
        List<String> lines = Files.readAllLines(result);
        if (lines.size() < 2 || !lines.get(0).equals(HEADER) || !lines.get(lines.size() - 1).equals("E")) return "wrote a result that does not start and end as the probe writes it";
        for (String line : lines.subList(1, lines.size() - 1)) {
            java.util.regex.Matcher o = RESULT.matcher(line);
            if (o.matches()) {
                run.results.put(o.group(1) + " " + o.group(2), o.group(3));
                continue;
            }
            java.util.regex.Matcher r = RECORD.matcher(line);
            Object said = r.matches() && Integer.parseInt(r.group(2)) < roots && Integer.parseInt(r.group(3)) < folders ? quiet(r.group(4)) : null;
            if (!(said instanceof List<?> list) || !entry(line.charAt(0), list)) return "wrote a line in its result that cannot be read";
            (line.charAt(0) == 'V' ? run.resolves : run.reads).computeIfAbsent(r.group(2) + " " + r.group(3), k -> new ArrayList<>()).add(new ArrayList<>(list));
        }
        for (int i = 0; i < roots; i++) for (int j = 0; j < folders; j++) if (!run.results.containsKey(i + " " + j)) return "gave no result for a stand-in";
        if (run.results.size() != roots * folders) return "gave a result for a stand-in it was not given";
        return null;
    }

    // A resolution: the file, a hash of what was asked, the file it gave or null; a read: the file and a hash of what it held, or why it could not.
    private static boolean entry(char kind, List<?> e) {
        boolean file = e.size() > 0 && e.get(0) instanceof String f && Path.of(f).isAbsolute();
        if (kind == 'V') return e.size() == 3 && file && e.get(1) instanceof String h && h.matches("[0-9a-f]{64}") && (e.get(2) == null || e.get(2) instanceof String g
                && Path.of(g).isAbsolute());
        return e.size() == 2 && file && e.get(1) instanceof String h && HASH.matcher(h).matches();
    }

    private static Proc node(Path cwd, Path hooks, Path script, Map<String, String> env, int timeoutSeconds) {
        return Proc.runWithEnv(cwd, env, null, timeoutSeconds, "node", "--import", hooks.toUri().toString(), script.toString());
    }
}
