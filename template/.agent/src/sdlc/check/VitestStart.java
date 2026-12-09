package sdlc.check;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.regex.Pattern;

import sdlc.core.Ctx;
import sdlc.mandate.Mandate;
import sdlc.util.Proc;

// The start of obligation 2: before anything of the change runs, Vitest is started once in each project the check would run a test in, on a copy of
// the base commit that holds nothing of the change, by a script of the check's own that reads the configuration as Vitest's CLI does, writes the files
// Vitest read as its configuration, the files its resolved configuration names and the modules its own loader holds, and then ends the process: no
// test file is looked for and no global setup runs. Two gates write down every file loaded and refuse a file of the working folder, so no file of
// the change runs: a hook in Node, and a plugin of Vite on the root server for what Vitest's own loader reads. It only raises obligation 2.
public final class VitestStart {
    private VitestStart() {}

    static final String SOURCE = "read from git and from Vitest, started on the code before the change";

    // How the start reaches Vitest; the self tests put a stand-in here. null: Vitest is not installed.
    public interface Starter {
        Proc start(Path checkout, String project, Path hooks, List<String> args, Map<String, String> env, int timeoutSeconds);
    }

    public static volatile Starter starter = VitestStart::node;

    // The environment the started Node inherits; the self tests put a stand-in here.
    public static volatile Function<String, String> inherited = System::getenv;

    // The working folder that the copy of the code before the change must lie outside of; the self tests put a folder here that holds the copy.
    public static volatile java.util.function.Supplier<Path> workingFolder = () -> Ctx.root;

    // Set while the start runs, and only then; it holds no path: the start's own files write their paths into themselves.
    private static final String STARTING = "SDLC_VITEST_START";

    static final String HEADER = "sdlc-vitest-start 1";

    // The modules each hook of the check imports.
    static final String IMPORTS = """
            import * as nodeModule from 'node:module';
            import nodeModuleObject from 'node:module';
            import childProcess from 'node:child_process';
            import workerThreads from 'node:worker_threads';
            import fsObject, { appendFileSync, realpathSync, statSync } from 'node:fs';
            import { fileURLToPath, pathToFileURL } from 'node:url';
            import { resolve as resolvePath, sep } from 'node:path';
            """;

    // Nothing leaves the thread where a hook of the check stands: what it refuses (a process, a thread, a loader, a binding), as it starts.
    static final String REFUSALS = """
            const append = appendFileSync, real = realpathSync, stat = statSync, toPath = fileURLToPath, toURL = pathToFileURL, quote = JSON.stringify;
            if (typeof nodeModule.registerHooks !== 'function') throw new Error('sdlc check: this Node has no module.registerHooks');
            // Nothing leaves this thread, where the hook stands: a process, a thread or a loader of its own is refused, but for what Vitest starts itself.
            const refuse = (what) => {
              append(to, 'P ' + quote(String(what).slice(0, 300)) + '\\n');
              throw new Error('sdlc check: the start may not start ' + what);
            };
            // The commands tinypool runs to count the CPUs (tinypool/dist/index.js, physicalCpuCount):
            const OWN = [
              // on Linux, the physical CPUs
              'cat /proc/cpuinfo | grep "physical id" | sort |uniq | wc -l',
              // on Linux, the cores of each
              'cat /proc/cpuinfo | grep "core id" | sort | uniq | wc -l',
              // on macOS
              'sysctl -n hw.physicalcpu_max',
            ];
            // esbuild's own service, which Vite bundles the configuration with: its executable, installed in node_modules.
            const esbuild = (file, args) => {
              let parts;
              try { parts = real(String(file)).split(sep); } catch { return false; }
              const n = parts.length, at = (i) => parts[n - i];
              const installed = at(2) === 'bin' && at(1) === 'esbuild' && ((at(3) === 'esbuild' && at(4) === 'node_modules') || (at(4) === '@esbuild' && at(5) === 'node_modules'));
              return installed && typeof args[0] === 'string' && args[0].startsWith('--service=');
            };
            const shown = (file, args) => [file, ...(Array.isArray(args) ? args : [])].map(String).join(' ');
            const keep = (wrapper, was) => Object.defineProperties(wrapper, Object.getOwnPropertyDescriptors(was));
            const spawn = childProcess.ChildProcess.prototype.spawn;
            childProcess.ChildProcess.prototype.spawn = keep(function (options) {
              const args = options && Array.isArray(options.args) ? options.args.slice(1) : [];
              if (!(options && esbuild(options.file, args))) refuse('a process (' + shown(options && options.file, args) + ')');
              return spawn.call(this, options);
            }, spawn);
            for (const name of ['spawnSync', 'execFileSync']) {
              const was = childProcess[name];
              childProcess[name] = keep(function (file, args, ...rest) {
                if (!esbuild(file, Array.isArray(args) ? args : [])) refuse('a process (' + shown(file, args) + ')');
                return was.call(this, file, args, ...rest);
              }, was);
            }
            const execSync = childProcess.execSync;
            childProcess.execSync = keep(function (command, ...rest) {
              if (!OWN.includes(command)) refuse('a process (' + String(command) + ')');
              return execSync.call(this, command, ...rest);
            }, execSync);
            // Node's internal bindings go round each gate (fs, spawn_sync, process_wrap), and Vitest's own start asks for none.
            process.binding = keep(function (name) {
              append(to, 'B ' + quote(String(name).slice(0, 300)) + '\\n');
              throw new Error('sdlc check: the start may not ask for the binding ' + name);
            }, process.binding);
            if (typeof process.execve === 'function') process.execve = keep(function (file) { refuse('a process (process.execve ' + String(file) + ')'); }, process.execve);
            const Worker = workerThreads.Worker;
            workerThreads.Worker = class extends Worker {
              constructor(file, options) {
                refuse('a thread (' + String(file) + ')');
                super(file, options);
              }
            };
            nodeModuleObject.register = keep(function (specifier) { refuse('a module loader of its own (' + String(specifier) + ')'); }, nodeModuleObject.register);
            """;

    // The inspector, refused as a binding is; and the module system's own exports made to match what the hook changed.
    static final String INSPECTOR = """
            // An inspector session reaches Node's internals round each gate, as a binding does; Vitest's own start opens none (coverage connects
            // its session in the workers).
            for (const name of ['node:inspector', 'node:inspector/promises']) {
              let inspector;
              try { inspector = nodeModuleObject.createRequire(import.meta.url)(name); } catch { continue; }
              if (typeof inspector.open === 'function') inspector.open = keep(function () { refuse('the inspector (inspector.open)'); }, inspector.open);
              const session = inspector.Session && inspector.Session.prototype;
              for (const way of ['connect', 'connectToMainThread']) {
                if (session && Object.hasOwn(session, way)) session[way] = keep(function () { refuse('an inspector session (Session.' + way + ')'); }, session[way]);
              }
            }
            nodeModuleObject.syncBuiltinESMExports();
            """;

    // Node runs this before Vitest (--import). module.registerHooks sees import, require and createRequire alike; a Node without it starts nothing.
    static final String HOOKS = """
            // sdlc check: every file Node resolves or loads while Vitest starts is written down; a file of the working folder outside node_modules is
            // refused, so it never runs
            """ + IMPORTS + """
            const to = @LOADED@, work = @WORK@, copy = @COPY@;
            """ + REFUSALS + """
            // A read through fs of a file of the working folder outside node_modules is answered with the copy's file at the same place, or refused where
            // the copy holds none: as Node's loader, so a loader of the configuration's own reads no file of the change. A read stream opens with fs.open.
            // A file of the copy outside node_modules that is read is written down: the configuration may take part of itself from it.
            const asPath = (p) => {
              if (p instanceof URL) p = p.href;
              else if (Buffer.isBuffer(p)) p = p.toString();
              if (typeof p !== 'string') return undefined;
              if (p.startsWith('file:')) {
                try { p = toPath(p); } catch { return undefined; }
              }
              return resolvePath(p);
            };
            const answer = (p) => {
              const at = asPath(p);
              if (at === undefined) return p;
              let r;
              try { r = real(at); } catch { return p; }
              if (!inWork(r)) {
                if (ofCopy(r)) {
                  let file = false;
                  try { file = stat(r).isFile(); } catch {}
                  if (file) append(to, 'F ' + quote(r) + '\\n');
                }
                return p;
              }
              const there = copy + r.slice(work.length);
              let file = false;
              try { file = stat(there).isFile(); } catch {}
              if (file) {
                append(to, 'D ' + quote(there) + '\\n');
                return there;
              }
              append(to, 'X ' + quote(r) + '\\n');
              throw new Error('sdlc check: the start may not read ' + r + ', a file of the working folder');
            };
            // Whether flags of open read the file: those that only write do not.
            const reads = (flags) => {
              if (flags === undefined || flags === null) return true;
              if (typeof flags === 'number') return (flags & 3) !== fsObject.constants.O_WRONLY;
              return /[r+]/.test(String(flags));
            };
            // The forms of a function: sync throws, callback calls back with the refusal, promise rejects.
            const sync = (holder, name, at = [0], flagsAt = -1) => {
              const was = holder[name];
              if (typeof was !== 'function') return;
              holder[name] = keep(function (...args) {
                if (flagsAt < 0 || reads(args[flagsAt])) for (const i of at) args[i] = answer(args[i]);
                return was.apply(this, args);
              }, was);
            };
            const callback = (holder, name, at = [0], flagsAt = -1) => {
              const was = holder[name];
              if (typeof was !== 'function') return;
              holder[name] = keep(function (...args) {
                try {
                  if (flagsAt < 0 || typeof args[flagsAt] === 'function' || reads(args[flagsAt])) for (const i of at) args[i] = answer(args[i]);
                } catch (e) {
                  const done = args.findLast((a) => typeof a === 'function');
                  if (done === undefined) throw e;
                  process.nextTick(done, e);
                  return undefined;
                }
                return was.apply(this, args);
              }, was);
            };
            const promised = (holder, name, at = [0], flagsAt = -1) => {
              const was = holder[name];
              if (typeof was !== 'function') return;
              holder[name] = keep(function (...args) {
                try {
                  if (flagsAt < 0 || reads(args[flagsAt])) for (const i of at) args[i] = answer(args[i]);
                } catch (e) {
                  return Promise.reject(e);
                }
                return was.apply(this, args);
              }, was);
            };
            sync(fsObject, 'readFileSync');
            sync(fsObject, 'openSync', [0], 1);
            sync(fsObject, 'copyFileSync');
            sync(fsObject, 'cpSync');
            sync(fsObject, 'linkSync');
            sync(fsObject, 'renameSync');
            callback(fsObject, 'readFile');
            callback(fsObject, 'open', [0], 1);
            callback(fsObject, 'copyFile');
            callback(fsObject, 'cp');
            callback(fsObject, 'link');
            callback(fsObject, 'rename');
            promised(fsObject, 'openAsBlob');
            for (const name of ['readFile', 'copyFile', 'cp', 'link', 'rename']) promised(fsObject.promises, name);
            promised(fsObject.promises, 'open', [0], 1);
            // process.loadEnvFile reads its file in Node's own code, past the functions above: its path is answered the same way.
            if (typeof process.loadEnvFile === 'function') {
              const loadEnvFile = process.loadEnvFile;
              process.loadEnvFile = keep(function (file = '.env') { return loadEnvFile.call(this, answer(file)); }, loadEnvFile);
            }
            """ + INSPECTOR + """
            const inWork = (p) => (p === work || p.startsWith(work + sep)) && !p.slice(work.length).split(sep).includes('node_modules');
            const ofCopy = (p) => p.startsWith(copy + sep) && !p.slice(copy.length).split(sep).includes('node_modules');
            const path = (url) => {
              let p = toPath(url);
              try { p = real(p); } catch {}
              return p;
            };
            const seen = (kind, url) => {
              if (typeof url !== 'string' || !url.startsWith('file:')) return;
              const p = path(url), refused = inWork(p);
              append(to, (refused ? 'X ' : kind + ' ') + quote(p) + '\\n');
              if (refused) throw new Error('sdlc check: the start may not load ' + p + ', a file of the working folder');
            };
            // A file of the working folder that the copy holds at the same place is answered with the copy's file, never with the working folder's.
            const inCopy = (url) => {
              if (typeof url !== 'string' || !url.startsWith('file:')) return undefined;
              const p = path(url);
              if (!inWork(p)) return undefined;
              const there = copy + p.slice(work.length);
              try { return stat(there).isFile() ? there : undefined; } catch { return undefined; }
            };
            nodeModule.registerHooks({
              resolve(specifier, context, next) {
                let r;
                try { r = next(specifier, context); } catch (e) { append(to, 'M ' + quote(String(e && e.message)) + '\\n'); throw e; }
                const there = inCopy(r.url);
                if (there !== undefined) {
                  append(to, 'D ' + quote(there) + '\\n');
                  return { ...r, url: toURL(there).href };
                }
                seen('R', r.url);
                return r;
              },
              load(url, context, next) { seen('L', url); return next(url, context); },
            });
            append(to, 'sdlc-vitest-start 1\\n');
            """;

    // Node runs this in place of Vitest's CLI. It reads the configuration as the CLI does (createVitest, and the coverage provider where coverage is
    // on), never calls start(), so no test file is looked for and no global setup runs, writes the account, and ends. Its plugin goes first on the
    // root server, whose loader reads the configuration's imports: resolveId, load and transform each refuse a file of the working folder (transform
    // runs for every plugin, where resolveId and load end at the first that answers). Vitest 3.2.4 resolves each of KEYS to a path from the
    // project's root; pool and the coverage provider only where they are not built in. What Vitest resolves only when it runs a test (the
    // environments, the pools of poolMatchGlobs, what its workers preload) the script resolves, and reports as late: an environment through the
    // project's resolveId, a preload by its path, by an installed or linked package's name as the package's whole folder, or by the project's own
    // package (its name or an entry of its imports) as each file the entry names.
    static final String START = """
            // sdlc check: Vitest, started on the code before the change without running anything: the files it read as its configuration, the
            // files its resolved configuration names and the modules its own loader holds, as Vitest has them; a file of the working folder outside
            // node_modules is refused, so it never runs
            import { appendFileSync, existsSync as exists, readFileSync, realpathSync, statSync, writeFileSync } from 'node:fs';
            import { createRequire } from 'node:module';
            import { dirname, isAbsolute, join, resolve as resolvePath, sep } from 'node:path';
            import { fileURLToPath, pathToFileURL } from 'node:url';
            const append = appendFileSync, real = realpathSync, write = writeFileSync, quote = JSON.stringify, exit = process.exit.bind(process);
            const env = process.env, to = @LOADED@, work = @WORK@, copy = @COPY@, failTo = @FAILED@, reportTo = @REPORT@;
            const failed = (why) => {
              write(failTo, String(why).split('\\n')[0].slice(0, 400));
              exit(1);
            };
            const inWork = (p) => (p === work || p.startsWith(work + sep)) && !p.slice(work.length).split(sep).includes('node_modules');
            const path = (id) => {
              if (typeof id !== 'string' || id.startsWith('\\0')) return undefined;
              let p = id.replace(/[?#].*$/, '');
              if (p.startsWith('/@fs/')) p = p.slice(4);
              if (!isAbsolute(p)) return undefined;
              try { return real(p); } catch { return p; }
            };
            const gate = (id) => {
              const p = path(id);
              if (p === undefined) return;
              if (!inWork(p)) return append(to, 'V ' + quote(p) + '\\n');
              append(to, 'X ' + quote(p) + '\\n');
              throw new Error('sdlc check: the start may not load ' + p + ', a file of the working folder');
            };
            // A file of the working folder that the copy holds at the same place is answered with the copy's file, never with the working folder's.
            const inCopy = (p) => {
              const there = copy + p.slice(work.length);
              try { return statSync(there).isFile() ? there : undefined; } catch { return undefined; }
            };
            const plugin = {
              name: 'sdlc-check-gate',
              enforce: 'pre',
              async resolveId(source, importer, options) {
                const r = await this.resolve(source, importer, { ...options, skipSelf: true });
                if (!r || r.external) return r;
                const p = path(r.id), there = p !== undefined && inWork(p) ? inCopy(p) : undefined;
                if (there === undefined) {
                  gate(r.id);
                  return r;
                }
                append(to, 'D ' + quote(there) + '\\n');
                const rest = r.id.match(/[?#].*$/);
                return { ...r, id: there + (rest ? rest[0] : '') };
              },
              load(id) { gate(id); return null; },
              transform(code, id) { gate(id); return null; },
            };
            const KEYS = ['setupFiles', 'globalSetup', 'snapshotSerializers', 'runner', 'snapshotEnvironment', 'diff', 'workspace', 'pool'];
            const paths = (v) => (typeof v === 'string' ? v : Array.isArray(v) ? v.filter((x) => typeof x === 'string') : undefined);
            const keys = (m) => (m && typeof m.keys === 'function' ? [...m.keys()].filter((k) => typeof k === 'string') : undefined);
            const of = (config, server, runner) => {
              const out = { named: {} };
              const vite = server && server.config;
              if (vite && 'configFile' in vite) out.configFile = typeof vite.configFile === 'string' ? vite.configFile : null;
              if (vite && Array.isArray(vite.configFileDependencies)) out.dependencies = paths(vite.configFileDependencies);
              if (config && typeof config.root === 'string') out.root = config.root;
              for (const k of KEYS) if (config && paths(config[k]) !== undefined) out.named[k] = paths(config[k]);
              const custom = config && config.coverage ? paths(config.coverage.customProviderModule) : undefined;
              if (custom !== undefined) out.named['coverage.customProviderModule'] = custom;
              const graph = keys(server && server.moduleGraph && server.moduleGraph.fileToModulesMap);
              if (graph !== undefined) out.graph = graph;
              const cache = keys(runner && runner.moduleCache);
              if (cache !== undefined) out.cache = cache;
              return out;
            };
            // The names Vitest resolves only when it runs a test, which no loader has seen yet: the environment of each test file, the pools of
            // poolMatchGlobs and what its workers load first. Each is resolved here as Vitest's worker resolves it (loadEnvironment, through the project's
            // resolveId), and loaded by nothing. DOCBLOCKS: the environments each test file names in a comment, as the check read them from git.
            const DOCBLOCKS = @DOCBLOCKS@;
            const BUILT_IN_ENVIRONMENTS = ['node', 'jsdom', 'happy-dom', 'edge-runtime'];
            const BUILT_IN_POOLS = ['threads', 'forks', 'vmThreads', 'vmForks', 'typescript', 'browser'];
            const PRELOADS = ['--import', '--require', '-r', '--loader', '--experimental-loader'];
            const under = (root, p) => typeof root === 'string' && (p === root || p.startsWith(root + sep));
            const resolved = async (p, id) => {
              const r = await p.vitenode.resolveId(id, undefined, 'ssr');
              const file = r && typeof r.id === 'string' ? path(r.id) : undefined;
              return file === undefined ? null : file;
            };
            const environment = async (p, name) => {
              const root = p.config.root;
              if (name[0] === '.' || name[0] === '/') return resolved(p, resolvePath(root, name));
              const id = (await p.vitenode.resolveId('vitest-environment-' + name, undefined, 'ssr'))?.id ?? resolvePath(root, name);
              return resolved(p, id);
            };
            // What a worker's --import or --require names, from the folder the workers start in: a path is a file. A package's name that node_modules
            // holds is the package's whole folder, since which of its files Node takes depends on the conditions it resolves with (Vitest adds its
            // own), and each file outside it that its main or exports name. The package that folder lies in, by its name or by an entry of its
            // imports, is each file that the entry names under any condition, not its folder: that is the project's own. A file of null where none is found.
            const scope = (from) => {
              for (let at = from; ; at = dirname(at)) {
                if (exists(join(at, 'package.json'))) return at;
                if (dirname(at) === at) return null;
              }
            };
            const manifest = (folder) => {
              try { return JSON.parse(readFileSync(join(folder, 'package.json'), 'utf8')); } catch { return undefined; }
            };
            // Every target that a value of exports or imports names under any condition: each string in it, a * filled in.
            const targets = (v, fill, out = []) => {
              if (typeof v === 'string') out.push(fill === undefined ? v : v.replaceAll('*', fill));
              else if (Array.isArray(v)) for (const x of v) targets(x, fill, out);
              else if (v !== null && typeof v === 'object') for (const x of Object.values(v)) targets(x, fill, out);
              return out;
            };
            // The targets of the entry of exports or imports that matches key, by its name or by a pattern with one *, as Node picks it.
            const entry = (map, key) => {
              if (map === null || typeof map !== 'object' || Array.isArray(map)) return undefined;
              if (Object.hasOwn(map, key) && !key.includes('*')) return targets(map[key]);
              let best;
              for (const k of Object.keys(map)) {
                const star = k.indexOf('*'), head = k.slice(0, star), tail = k.slice(star + 1);
                if (star < 0 || star !== k.lastIndexOf('*') || key.length < k.length || !key.startsWith(head) || !key.endsWith(tail)) continue;
                if (best === undefined || head.length > best.head.length || (head.length === best.head.length && k.length > best.k.length)) best = { k, head, tail };
              }
              return best === undefined ? undefined : targets(map[best.k], key.slice(best.head.length, key.length - best.tail.length));
            };
            const sugar = (e) => typeof e === 'string' || Array.isArray(e) || (e !== null && typeof e === 'object' && !Object.keys(e).some((k) => k.startsWith('.')))
              ? { '.': e } : e;
            const nameOf = (spec) => spec.split('/').slice(0, spec[0] === '@' ? 2 : 1).join('/');
            const installed = (spec, from) => {
              for (let at = from; ; at = dirname(at)) {
                const there = join(at, 'node_modules', nameOf(spec));
                let folder;
                try { if (statSync(there).isDirectory()) folder = real(there); } catch {}
                if (folder !== undefined) return [{ folder }, ...outside(there, folder)];
                if (dirname(at) === at) return [{ file: null }];
              }
            };
            // The files that a package's main and exports name outside its folder, from the path node_modules gives it, as Node resolves them.
            const outside = (there, folder) => {
              const pkg = manifest(there), out = [];
              if (pkg === undefined || pkg === null) return out;
              const list = pkg.exports === undefined ? [] : targets(sugar(pkg.exports)).filter((t) => !t.includes('*') && (t.startsWith('./') || t.startsWith('../')));
              if (typeof pkg.main === 'string') list.push(pkg.main);
              for (const t of list) {
                try {
                  const p = real(resolvePath(there, t));
                  if (!under(folder, p) && statSync(p).isFile() && !out.some((o) => o.file === p)) out.push({ file: p });
                } catch {}
              }
              return out;
            };
            // The files that targets of the project's own package name: a path from its folder that is a file, a package's name as above; none found is null.
            const files = (own, list) => {
              const out = [];
              for (const t of list === undefined ? [] : list) {
                if (t.startsWith('./') || t.startsWith('../')) {
                  try {
                    const p = real(resolvePath(own, t));
                    if (statSync(p).isFile() && !out.some((o) => o.file === p)) out.push({ file: p });
                  } catch {}
                } else if (t !== '' && !t.startsWith('node:') && !t.startsWith('#') && !isAbsolute(t)) {
                  out.push(...installed(t, own));
                }
              }
              return out.length === 0 ? [{ file: null }] : out;
            };
            const bare = (spec) => {
              const here = process.cwd(), own = scope(here), pkg = own === null ? undefined : manifest(own);
              const mine = pkg !== undefined && pkg !== null && typeof pkg === 'object';
              if (spec[0] === '#') return mine ? files(own, entry(pkg.imports, spec)) : [{ file: null }];
              if (mine && pkg.name === nameOf(spec) && pkg.exports !== undefined) return files(own, entry(sugar(pkg.exports), '.' + spec.slice(nameOf(spec).length)));
              return installed(spec, here);
            };
            const preload = (spec) => {
              if (typeof spec !== 'string' || spec === '') return [{ file: null }];
              try {
                if (spec.startsWith('file:')) return [{ file: real(fileURLToPath(spec)) }];
                if (spec[0] === '.' || isAbsolute(spec)) return [{ file: real(resolvePath(process.cwd(), spec)) }];
              } catch {
                return [{ file: null }];
              }
              return bare(spec);
            };
            const late = async (p) => {
              const c = p.config, out = [];
              const env = async (key, name) => {
                if (typeof name !== 'string' || BUILT_IN_ENVIRONMENTS.includes(name)) return;
                let file = null;
                try { file = await environment(p, name); } catch {}
                out.push({ key, name, file });
              };
              const argv = (key, list) => {
                for (let i = 0; i < list.length; i++) {
                  const a = String(list[i]), eq = a.indexOf('='), flag = eq < 0 ? a : a.slice(0, eq);
                  if (!PRELOADS.includes(flag)) {
                    out.push({ key, option: a });
                    continue;
                  }
                  const spec = eq < 0 ? list[++i] : a.slice(eq + 1);
                  for (const found of preload(spec)) out.push({ key, name: String(spec), ...found });
                }
              };
              await env('environment', c.environment);
              for (const pair of Array.isArray(c.environmentMatchGlobs) ? c.environmentMatchGlobs : []) if (Array.isArray(pair)) await env('environmentMatchGlobs', pair[1]);
              for (const [file, names] of Object.entries(DOCBLOCKS)) {
                const at = join(copy, file);
                if (!under(c.root, at) && ctx.projects.some((q) => under(q.config.root, at))) continue;
                for (const name of names) await env('@vitest-environment in ' + file, name);
              }
              for (const pair of Array.isArray(c.poolMatchGlobs) ? c.poolMatchGlobs : []) {
                if (!Array.isArray(pair) || typeof pair[1] !== 'string' || BUILT_IN_POOLS.includes(pair[1])) continue;
                out.push({ key: 'poolMatchGlobs', name: pair[1], file: isAbsolute(pair[1]) ? path(pair[1]) ?? null : null });
              }
              const nodeOptions = (key, options) => {
                if (/["'\\\\]/.test(options) || [...options].some((ch) => ch !== ' ' && (ch.charCodeAt(0) < 32 || ch.charCodeAt(0) === 127))) {
                  out.push({ key, option: options });
                } else {
                  argv(key, options.split(' ').filter((o) => o !== ''));
                }
              };
              // The pools start their workers with the options of the top configuration (vitest.config.poolOptions, ctx.config.env); a project's are read too.
              for (const at of c === ctx.config ? [c] : [c, ctx.config]) {
                for (const pool of ['threads', 'forks', 'vmThreads', 'vmForks']) {
                  const list = at.poolOptions && at.poolOptions[pool] && at.poolOptions[pool].execArgv;
                  if (Array.isArray(list)) argv('poolOptions.' + pool + '.execArgv', list);
                }
                const options = at.env && at.env.NODE_OPTIONS;
                if (typeof options === 'string') nodeOptions('env.NODE_OPTIONS', options);
              }
              // The workers get {...process.env, ...ctx.config.env}: NODE_OPTIONS that the configuration's own code set, where the top configuration's
              // env sets none.
              const top = ctx.config.env && ctx.config.env.NODE_OPTIONS;
              if (typeof top !== 'string' && typeof process.env.NODE_OPTIONS === 'string') nodeOptions('process.env.NODE_OPTIONS', process.env.NODE_OPTIONS);
              return out;
            };
            const server = (p) => { try { return p.vite; } catch { return undefined; } };
            // esbuild, which bundles the configuration, says what it could not resolve in errors, and only that it failed in its message.
            const firstLine = (e) => {
              const first = e && Array.isArray(e.errors) ? e.errors[0] : undefined;
              if (first && typeof first.text === 'string') return first.text;
              return e && typeof e.message === 'string' ? e.message : e;
            };
            // What Vite loads only when it transforms a CSS file, in the test runs: its PostCSS configuration, what that imports and what its plugins
            // load (a Tailwind configuration, say). Vite's own preprocessCSS, on an empty stand-in that no file holds, loads them now, under the gates,
            // once for each configuration of Vite; its plugins then run on nothing. The list marks where it begins and ends: what a plugin reads
            // through fs there (a scan of the sources) is not counted, what Node loads there is.
            const css = new Map();
            const cssOf = async (vite, p) => {
              if (typeof vite === 'string') return vite;
              if (typeof vite.preprocessCSS !== 'function') return 'Vite ' + vite.version + ' has no preprocessCSS';
              const s = server(p), config = s && s.config;
              if (!config || typeof p.config.root !== 'string') return 'the project has no configuration of Vite';
              if (!css.has(config)) {
                let why = null;
                append(to, 'S "css"\\n');
                try {
                  await vite.preprocessCSS('', join(p.config.root, 'sdlc-check-stand-in.css'), config);
                } catch (e) {
                  why = 'Vite failed on a stand-in CSS file: ' + String(firstLine(e)).split('\\n')[0];
                } finally {
                  append(to, 'E "css"\\n');
                }
                css.set(config, why);
              }
              return css.get(config);
            };
            // What Vite reads only when it transforms a TypeScript file, in the test runs: the tsconfig.json nearest to the file and each file that it
            // extends. Vite's own transformWithEsbuild, on an empty stand-in in each folder of the code before the change that holds a tsconfig.json
            // (TSCONFIGS, as the check read them from git) and in the folder of each configuration file (whose chain esbuild reads by itself when it
            // bundles the configuration), reads each chain now, under the gates, all at once between S and E in the list. Each folder, with why not
            // where it could not.
            const TSCONFIGS = @TSCONFIGS@;
            // A chain that tsconfck could not read in the code before the change: only its code and the tsconfig file it names, as the message can
            // hold what a file holds. Whether the test runs read it so too, the check measures after the start (TsconfigProbe).
            const broken = (e) => {
              if (e && typeof e.code === 'string' && /^[A-Z][A-Z_]{0,39}$/.test(e.code) && typeof e.tsconfigFile === 'string' && isAbsolute(e.tsconfigFile)) {
                return { code: e.code, file: e.tsconfigFile };
              }
              return 'Vite failed on a stand-in TypeScript file: ' + String(firstLine(e)).split('\\n')[0];
            };
            const tsconfigOf = async (vite, configs) => {
              const folders = new Set(TSCONFIGS.map((f) => join(copy, f)));
              for (const c of configs) if (c && typeof c.configFile === 'string') folders.add(dirname(c.configFile));
              const out = {};
              for (const folder of folders) {
                out[folder] = typeof vite === 'string' ? vite : typeof vite.transformWithEsbuild !== 'function' ? 'Vite ' + vite.version + ' has no transformWithEsbuild' : null;
              }
              if (typeof vite === 'string' || typeof vite.transformWithEsbuild !== 'function' || folders.size === 0) return out;
              append(to, 'S "ts"\\n');
              try {
                await Promise.all([...folders].map((folder) => vite.transformWithEsbuild('', join(folder, 'sdlc-check-stand-in.ts')).catch((e) => {
                  out[folder] = broken(e);
                })));
              } finally {
                append(to, 'E "ts"\\n');
              }
              return out;
            };
            let ctx, report, vite, vitestNode;
            try {
              env.TEST = 'true';
              env.VITEST = 'true';
              env.NODE_ENV ??= 'test';
              vitestNode = createRequire(join(process.cwd(), 'sdlc-start.js')).resolve('vitest/node');
              const api = await import(pathToFileURL(vitestNode).href);
              if (typeof api.createVitest !== 'function') failed('vitest/node has no createVitest');
              ctx = await api.createVitest('test', { watch: false, run: true, reporters: ['junit'] }, { plugins: [plugin] });
              if (!Array.isArray(ctx.projects)) failed('Vitest has no list of its projects');
              if (ctx.config && ctx.config.coverage && ctx.config.coverage.enabled) {
                if (typeof ctx.initCoverageProvider !== 'function') failed('coverage is on, and Vitest has no initCoverageProvider');
                await ctx.initCoverageProvider();
              }
            } catch (e) {
              failed(firstLine(e));
            }
            // Vite as Vitest imports it, from vitest/node; or why not.
            let viteAt;
            try {
              viteAt = real(createRequire(vitestNode).resolve('vite'));
              vite = await import(pathToFileURL(viteAt).href);
            } catch (e) {
              vite = 'Vite cannot be loaded as Vitest loads it: ' + String(firstLine(e)).split('\\n')[0];
            }
            try {
              const root = server(ctx);
              report = { version: ctx.version, top: of(ctx.config, root, ctx.runner) };
              if ('_workspaceConfigPath' in ctx) report.workspaceFile = typeof ctx._workspaceConfigPath === 'string' ? ctx._workspaceConfigPath : null;
              report.projects = [];
              for (const p of ctx.projects) {
                const s = server(p), out = of(p.config, s, p.runner);
                out.own = s !== root || p.runner !== ctx.runner;
                out.late = await late(p);
                out.css = await cssOf(vite, p);
                report.projects.push(out);
              }
              report.tsconfig = await tsconfigOf(vite, [root, ...ctx.projects.map(server)].map((s) => s && s.config));
              if (typeof vite !== 'string') report.vite = viteAt;
              report.required = Object.keys(createRequire(import.meta.url).cache);
            } catch (e) {
              failed(firstLine(e));
            }
            write(reportTo, JSON.stringify(report));
            exit(0);
            """;

    record Found(List<String> violated, List<String> unknown) {}

    // The hook, with the paths it writes to and keeps apart written into it as JSON strings, in one pass.
    public static String hooks(Path loaded, Path work, Path copy) {
        return filled(HOOKS, Map.of("LOADED", js(loaded), "WORK", js(work), "COPY", js(copy)));
    }

    // The start script, the same way.
    public static String script(Path loaded, Path work, Path copy, Path failed, Path report, Map<String, List<String>> docblocks, List<String> tsconfigs) {
        return filled(START, Map.of("LOADED", js(loaded), "WORK", js(work), "COPY", js(copy), "FAILED", js(failed), "REPORT", js(report), "DOCBLOCKS",
                sdlc.util.Json.write(new java.util.TreeMap<String, Object>(docblocks)), "TSCONFIGS", sdlc.util.Json.write(new ArrayList<Object>(tsconfigs))));
    }

    // The folders of a tree outside node_modules that hold a tsconfig.json, from the top ("" for the top folder itself).
    static List<String> tsconfigFolders(String tree) {
        Proc ls = Proc.run(Ctx.root, "git", "ls-tree", "-r", "-z", "--name-only", "--full-tree", tree);
        if (!ls.ok()) throw new sdlc.core.UsageException("cannot list the files of the code before the change (git ls-tree: " + ls.err().strip() + ")");
        Set<String> folders = new TreeSet<>();
        for (String path : ls.out().split("\0")) {
            if (!(path.equals("tsconfig.json") || path.endsWith("/tsconfig.json")) || List.of(path.split("/")).contains("node_modules")) continue;
            folders.add(path.substring(0, path.length() - "tsconfig.json".length()).replaceAll("/$", ""));
        }
        return new ArrayList<>(folders);
    }

    // The environments a test file names in a comment, as Vitest reads them when it runs it (groupFilesByEnv); Vitest takes the first, the check takes each.
    private static final Pattern DOCBLOCK = Pattern.compile("@(?:vitest|jest)-environment\\s+([\\w-]+)\\b");

    public static List<String> docblocks(String code) {
        List<String> names = new ArrayList<>();
        if (code == null) return names;
        java.util.regex.Matcher m = DOCBLOCK.matcher(code);
        while (m.find()) if (!names.contains(m.group(1))) names.add(m.group(1));
        return names;
    }

    private static String js(Path p) {
        return sdlc.util.Json.quote(p.toString());
    }

    // Each @NAME@ replaced by its literal, in one pass, so a literal that holds @NAME@ is not filled again.
    private static String filled(String text, Map<String, String> literals) {
        return Pattern.compile("@([A-Z]+)@").matcher(text).replaceAll(m -> java.util.regex.Matcher.quoteReplacement(literals.get(m.group(1))));
    }

    // The options of NODE_OPTIONS that the start lets through, one reason a line: none of them can name a file or code that Node would load.
    private static final List<Pattern> HARMLESS = List.of(
            // a size of memory or a count, in digits
            Pattern.compile("--(max-old-space-size|max-semi-space-size|stack-trace-limit)=[0-9]+"),
            // what Node prints about warnings, deprecations and stack traces
            Pattern.compile("--(enable-source-maps|no-warnings|no-deprecation|trace-warnings|trace-deprecation)"),
            // which algorithms OpenSSL offers
            Pattern.compile("--openssl-legacy-provider"),
            // whether the vm module may build ES modules, as Vitest's vmThreads pool asks
            Pattern.compile("--experimental-vm-modules"),
            // the order of the addresses that a host name resolves to
            Pattern.compile("--dns-result-order=(ipv4first|ipv6first|verbatim)"));

    // null where the check would run no test with Vitest, so nothing was started.
    static Found ask(Mandate m, Change change, List<Runner> runners, Sides sides, int timeout) {
        Set<String> tests = new LinkedHashSet<>();
        for (Mandate.Scenario s : m.scenarios()) tests.add(s.path());
        for (Mandate.Truth t : m.mustStayTrue()) tests.add(t.test());
        for (Change.File f : change.files) tests.add(f.path());
        tests.removeIf(p -> !Runners.Vitest.testFile(p));
        if (tests.isEmpty()) return null;
        Scratch pure = sides.old();
        Map<String, Map<String, List<String>>> projects = new java.util.TreeMap<>();
        for (String path : tests) {
            Runner owner = runners.stream().filter(r -> r.runs(pure.dir, path)).findFirst().orElse(null);
            if (!(owner instanceof Runners.Vitest)) continue;
            Map<String, List<String>> named = projects.computeIfAbsent(Runners.Vitest.project(pure.dir, path), k -> new java.util.TreeMap<>());
            List<String> names = docblocks(change.after(path));
            for (String name : docblocks(change.before(path))) if (!names.contains(name)) names.add(name);
            if (!names.isEmpty()) named.put(path, names);
        }
        if (projects.isEmpty()) return null;
        Set<String> changed = new LinkedHashSet<>();
        for (Change.File f : change.files) changed.add(f.path());
        Reading r = new Reading(pure.dir, changed);
        String unsafe = unsafe(pure.dir);
        if (unsafe != null) r.unknown.add(unsafe);
        else {
            List<String> tsconfigs = tsconfigFolders(change.base);
            for (Map.Entry<String, Map<String, List<String>>> e : projects.entrySet()) start(pure.dir, e.getKey(), e.getValue(), tsconfigs, timeout, r);
            // Where nothing else stops the tests, each chain the start read is measured in each tree they run in, before they run.
            if (!r.tsconfigs.isEmpty() && r.violated.isEmpty() && r.unknown.isEmpty()) r.unknown.addAll(TsconfigProbe.measure(r.tsconfigs, m, change, runners, sides, timeout));
        }
        return new Found(new ArrayList<>(r.violated), new ArrayList<>(r.unknown));
    }

    // A name of a file that Java cannot make a path of (under LANG=C, Java names files in ASCII, so not packages/café): the check cannot place the file,
    // so it is named, as far as it prints, and the line is unknown.
    static String unnamed(java.nio.file.InvalidPathException e, Path pure, String what) {
        String name = e.getInput();
        for (Path at : List.of(Reading.real(pure.toString()), pure, Reading.real(Ctx.root.toString()))) {
            if (name.startsWith(at + "/")) {
                name = name.substring(at.toString().length() + 1);
                break;
            }
        }
        String charset = System.getProperty("sun.jnu.encoding", "");
        boolean locale;
        try {
            locale = !java.nio.charset.Charset.forName(charset).newEncoder().canEncode(e.getInput());
        } catch (RuntimeException x) {
            locale = false;
        }
        return shown(name, 300) + " (" + what + ", and the check cannot name it as a file in Java (" + e.getReason() + ")"
                + (locale ? ": Java names files in the character set of the locale, here " + charset + ", which has no sign for this name; run the check under a "
                        + "UTF-8 locale, such as LANG=C.UTF-8" : "") + ")";
    }

    // Why the start cannot keep the change's code out, or null: an option of Node that it does not let through, or a copy that lies in the working folder.
    private static String unsafe(Path pure) {
        String options = nodeOptions(inherited.apply("NODE_OPTIONS"));
        if (options != null) return options;
        if (Reading.real(pure.toString()).startsWith(Reading.real(workingFolder.get().toString()))) return pure + " (the copy of the code before the change lies in the repository's "
                + "working folder, where the check's hook cannot keep it apart from the change: Vitest was not started on it)";
        return null;
    }

    // A line with the copy's paths as the repository's. On Windows the copy's folder comes written natively (Node, tsconfck) or with / (Vite):
    // either, followed by a separator, is taken off and the rest of that path is written with /. Where nothing follows the folder, it is "the copy".
    public static String asRepository(String line, String copy, char separator) {
        if (separator == '/') return line.replace(copy + "/", "").replace(copy, "the copy");
        String either = "(?:" + Pattern.quote(copy) + "|" + Pattern.quote(copy.replace(separator, '/')) + ")";
        java.util.regex.Matcher m = Pattern.compile(either + "(?:(?:" + Pattern.quote(String.valueOf(separator)) + "|/)([^\\s'\"]*))?").matcher(line);
        return m.replaceAll(r -> java.util.regex.Matcher.quoteReplacement(r.group(1) == null ? "the copy" : r.group(1).replace(separator, '/')));
    }

    private static final Pattern POSIX_QUOTED = Pattern.compile("'(/[^']+)'"), WINDOWS_QUOTED = Pattern.compile("'((?:[A-Za-z]:[\\\\/]|[\\\\/]{2}[^\\\\/'])[^']*)'");

    // The paths a message of Node's quotes that are absolute by their shape: /x; on Windows C:\x, C:/x or \\server\share.
    public static List<String> quotedPaths(String message, boolean windows) {
        List<String> out = new ArrayList<>();
        java.util.regex.Matcher m = (windows ? WINDOWS_QUOTED : POSIX_QUOTED).matcher(message);
        while (m.find()) out.add(m.group(1));
        return out;
    }

    // Why Node, given these NODE_OPTIONS, may run code before the check's hook, or null. Node splits them on spaces and reads quotes and backslashes;
    // this check reads no quote, no backslash and no control character, and passes the options it lets through to Node as they are.
    public static String nodeOptions(String options) {
        if (options == null || options.isBlank()) return null;
        String not = ": Vitest was not started on the code before the change; to have it started, run the check with NODE_OPTIONS unset or holding only "
                + "options that cannot name code, such as --max-old-space-size=4096)";
        if (options.contains("\"") || options.contains("'") || options.contains("\\")) return "NODE_OPTIONS (it holds a quote or a backslash, and this check does not read quoted options" + not;
        if (options.codePoints().anyMatch(c -> c != ' ' && (Character.isISOControl(c) || sdlc.util.SafeOut.unprintable(c)))) {
            return "NODE_OPTIONS (it holds a tab or another control character, which this check does not read" + not;
        }
        for (String o : options.split(" ")) {
            if (!o.isEmpty() && !harmless(o)) return "NODE_OPTIONS (it holds " + shown(o) + ", and this check lets through only options that cannot name code" + not;
        }
        return null;
    }

    // An option of Node that HARMLESS lets through, its name spelled with - where Node also takes _.
    static boolean harmless(String o) {
        int eq = o.indexOf('=');
        String spelled = (eq < 0 ? o : o.substring(0, eq)).replace('_', '-') + (eq < 0 ? "" : o.substring(eq));
        return HARMLESS.stream().anyMatch(h -> h.matcher(spelled).matches());
    }

    private static String shown(String o) {
        return shown(o, 60);
    }

    private static String shown(String o, int most) {
        return sdlc.util.SafeOut.clean(o.codePointCount(0, o.length()) > most ? o.substring(0, o.offsetByCodePoints(0, most)) + "..." : o);
    }

    private static void start(Path pure, String project, Map<String, List<String>> docblocks, List<String> tsconfigs, int timeout, Reading r) {
        String where = project.isEmpty() ? "the top folder" : project;
        Path tmp = null, temp = null;
        try (View view = new View(pure)) {
            String cannot = view.build(project);
            if (cannot != null) {
                r.unknown.add(where + " (Vitest was not started there on the code before the change: " + cannot + ")");
                return;
            }
            tmp = Files.createTempDirectory("sdlc-vitest-start").toRealPath();
            Path script = tmp.resolve("start.mjs"), report = tmp.resolve("start.json"), hooks = tmp.resolve("hooks.mjs"), loaded = tmp.resolve("loaded.txt");
            Path failure = tmp.resolve("failed.txt");
            Path work = Reading.real(Ctx.root.toString()), copy = Reading.real(pure.toString());
            Files.writeString(script, script(loaded, work, copy, failure, report, docblocks, tsconfigs));
            Files.writeString(hooks, hooks(loaded, work, copy));
            r.own = tmp;
            // A temporary folder of Node's own, empty, apart from the start's files: a cache that an earlier run left in the temporary folder (jiti's
            // node-jiti, which it runs on a hit) is not there.
            temp = Files.createTempDirectory("sdlc-vitest-tmp").toRealPath();
            // esbuild's sync API then runs its service with execFileSync, which the hook lets through by the binary's real path, not on a thread of its own.
            Map<String, String> env = Map.of("CI", "1", STARTING, "1", "ESBUILD_WORKER_THREADS", "0", "TMPDIR", temp.toString(), "TMP", temp.toString(), "TEMP",
                    temp.toString());
            Proc p = starter.start(pure, project, hooks, List.of(script.toString()), env, timeout);
            String no = p == null ? "vitest is not installed in the repository" : r.loaded(loaded, where);
            if (no == null) no = p.code() == 124 ? "it did not end within " + timeout + " seconds" : r.read(report, failure, where, project);
            if (no != null) r.unknown.add(where + " (Vitest, started there on the code before the change, gave no account of the files it reads: " + no + ")");
        } catch (IOException e) {
            r.unknown.add(where + " (Vitest could not be started there on the code before the change: " + e.getMessage() + ")");
        } catch (java.nio.file.InvalidPathException e) {
            r.unknown.add(unnamed(e, pure, "Vitest, started in " + where + " on the code before the change, reports this file"));
        } finally {
            if (tmp != null) Runners.deleteTree(tmp);
            if (temp != null) Runners.deleteTree(temp);
        }
    }

    private static Proc node(Path checkout, String project, Path hooks, List<String> args, Map<String, String> env, int timeoutSeconds) {
        Path entry = Runners.Vitest.dependencies(checkout, project);
        if (entry == null) return null;
        List<String> cmd = new ArrayList<>(List.of("node", "--import", hooks.toUri().toString()));
        cmd.addAll(args);
        return Proc.runWithEnv(checkout.resolve(project), env, null, timeoutSeconds, cmd.toArray(new String[0]));
    }

    // The most node_modules folders the start builds for one project; the self tests set it lower.
    public static volatile int maxViews = 1000;

    // The start's own node_modules: where the working folder has node_modules in a folder whose node_modules the test runs link (the project's
    // folder and the folders above it, no other), the copy gets a real folder whose entries link to the working folder's entries, except a package of
    // the repository (an entry whose real path lies in the working folder outside node_modules), which links to the same folder in the copy, and gets
    // a folder of its own in turn. Taken away again after the start, and a link named node_modules that it stood in place of put back: the copy is
    // used again for test runs, which link the working folder's node_modules whole.
    static final class View implements AutoCloseable {
        private final Path copy, root;
        private final List<Path> made = new ArrayList<>();
        private final List<Path[]> links = new ArrayList<>();
        private final Set<Path> visited = new java.util.HashSet<>();

        View(Path copy) {
            this.copy = copy;
            this.root = Reading.real(Ctx.root.toString());
        }

        // null once the folders stand, or why they cannot.
        String build(String project) {
            try {
                for (String dir : Runners.Vitest.folders(project)) {
                    Path work = Ctx.root.resolve(dir).resolve("node_modules");
                    String no = Files.isDirectory(work) ? folder(work, copy.resolve(dir).resolve("node_modules")) : null;
                    if (no != null) return no;
                }
                return null;
            } catch (IOException | RuntimeException e) {
                return "its node_modules cannot be built in the copy (" + e.getMessage() + ")";
            }
        }

        // The same in each of these folders of the copy that the working folder has node_modules in (the base view of TsconfigProbe); null once
        // they stand, or why they cannot: a folder that the copy lacks, or reaches through a link, is not built on.
        String at(Set<String> dirs) {
            try {
                for (String dir : dirs) {
                    Path work = Ctx.root.resolve(dir).resolve("node_modules"), there = copy.resolve(dir).normalize();
                    if (!Files.isDirectory(work)) continue;
                    if (!there.startsWith(copy) || !Files.isDirectory(there) || !Reading.real(there.toString()).equals(there)) return (dir.isEmpty() ? "the top folder" : dir)
                            + " is no folder of the copy, or is one through a link";
                    String no = folder(work, there.resolve("node_modules"));
                    if (no != null) return no;
                }
                return null;
            } catch (IOException | RuntimeException e) {
                return "its node_modules cannot be built in the copy (" + e.getMessage() + ")";
            }
        }

        private String folder(Path work, Path at) throws IOException {
            if (Files.isSymbolicLink(at)) {
                links.add(new Path[] {at, Files.readSymbolicLink(at)});
                Files.delete(at);
            } else if (Files.exists(at, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return null;
            if (made.size() >= maxViews) return "it needs more than " + maxViews + " folders of node_modules";
            Files.createDirectory(at);
            made.add(at);
            List<Path> entries;
            try (java.util.stream.Stream<Path> s = Files.list(work)) {
                entries = s.toList();
            }
            for (Path e : entries) {
                String name = String.valueOf(e.getFileName());
                if (name.startsWith(".") && !name.equals(".pnpm") && !name.equals(".bin")) continue;
                String no = null;
                if (name.startsWith("@") && Files.isDirectory(e, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                    Files.createDirectory(at.resolve(name));
                    try (java.util.stream.Stream<Path> s = Files.list(e)) {
                        for (Path p : s.toList()) if (no == null) no = entry(p, at.resolve(name).resolve(String.valueOf(p.getFileName())));
                    }
                } else no = entry(e, at.resolve(name));
                if (no != null) return no;
            }
            return null;
        }

        private String entry(Path e, Path to) throws IOException {
            Path real = Reading.real(e.toString());
            if (!real.startsWith(root) || Reading.installed(root.relativize(real))) {
                Files.createSymbolicLink(to, e);
                return null;
            }
            Path inCopy = copy.resolve(root.relativize(real));
            Files.createSymbolicLink(to, inCopy);
            Path nested = real.resolve("node_modules");
            if (Files.isDirectory(nested) && Files.isDirectory(inCopy, java.nio.file.LinkOption.NOFOLLOW_LINKS) && visited.add(real)) return folder(nested, inCopy.resolve("node_modules"));
            return null;
        }

        @Override
        public void close() {
            for (int i = made.size() - 1; i >= 0; i--) Runners.deleteTree(made.get(i));
            for (int i = links.size() - 1; i >= 0; i--) {
                try {
                    Files.createSymbolicLink(links.get(i)[0], links.get(i)[1]);
                } catch (IOException | RuntimeException e) {
                    System.err.println("[sdlc] could not put back the link " + links.get(i)[0] + ": " + e.getMessage());
                }
            }
        }
    }

    private static final String BY = "by Vitest's own account of the code before the change";

    private static final long MAX_BYTES = 10L * 1024 * 1024;

    // The keys of a configuration whose values must be paths Vitest resolved; the others may be a name that is no path (a pool that is built in,
    // a coverage provider that is not custom).
    private static final List<String> RESOLVED = List.of("setupFiles", "globalSetup", "snapshotSerializers", "runner", "snapshotEnvironment", "diff", "workspace");

    static final class Reading {
        final Path pure;
        final Set<String> changed;
        final Set<String> violated = new LinkedHashSet<>(), unknown = new LinkedHashSet<>();
        final List<String> missing = new ArrayList<>();
        // The folders whose tsconfig.json chain the start read, to be measured before the tests run.
        final List<TsconfigProbe.Folder> tsconfigs = new ArrayList<>();
        // The start's own folder (its script and its hook), whose files are not the repository's.
        Path own;

        Reading(Path pure, Set<String> changed) {
            this.pure = pure;
            this.changed = changed;
        }

        // The list the hook wrote: every file Node loaded, and those it refused. The reason it is no list, or null once its paths are placed.
        // A process, a thread or a loader that the configuration started, and the hook refused, comes first: the hook stands in this thread only.
        String loaded(Path list, String where) {
            List<String> lines;
            try {
                if (!Files.isRegularFile(list, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return "Node wrote no list of the files it loaded (the check's hook did not load: "
                        + "a Node without module.registerHooks, or one that did not start)";
                if (Files.size(list) > MAX_BYTES) return "its list of the files Node loaded is larger than " + (MAX_BYTES >> 20) + " MB";
                lines = Files.readAllLines(list);
            } catch (IOException e) {
                return "its list of the files Node loaded cannot be read (" + e.getMessage() + ")";
            }
            if (lines.isEmpty() || !lines.get(0).equals(HEADER)) return "its list of the files Node loaded does not start as the check's hook starts it";
            for (String line : lines.subList(1, lines.size())) {
                if (line.startsWith("P ") && json(line) instanceof String what) {
                    unknown.add(where + " (its configuration starts " + sdlc.util.SafeOut.clean(what) + " while Vitest starts, where the check cannot keep the change's "
                            + "files out: the check refused it)");
                }
                if (line.startsWith("B ") && json(line) instanceof String name) {
                    unknown.add(where + " (its configuration asks for Node's internal binding " + sdlc.util.SafeOut.clean(name) + " (process.binding) while Vitest starts, "
                            + "which goes round the check's gates: the check refused it)");
                }
            }
            // Between S and E, Vite read what it reads only in the test runs, for a stand-in. For CSS (its PostCSS configuration) what Node loads
            // there counts, what a plugin reads through fs there (a scan of the sources) does not; for TypeScript (a tsconfig.json and what it
            // extends) both count.
            String standIn = null;
            for (String line : lines.subList(1, lines.size())) {
                if (!(json(line) instanceof String p)) return "a line of its list of the files Node loaded cannot be read";
                String late = "css".equals(standIn) ? "Vite loads it with the PostCSS configuration, when it transforms CSS in the test runs"
                        : "ts".equals(standIn) ? "Vite reads it as the tsconfig.json of a folder or what that extends, when it transforms TypeScript in the test runs" : null;
                switch (line.charAt(0)) {
                    case 'R', 'L' -> {
                        if (!mine(p)) place(p, late != null ? late : "Node loaded it while Vitest started");
                    }
                    case 'V' -> place(p, "Vitest's own loader read it while Vitest started");
                    case 'D' -> place(p, "Vitest asked for it in the working folder while it started, and the check gave it the copy's file");
                    case 'F' -> {
                        if (standIn == null) place(p, "the configuration read it while Vitest started");
                        else if (standIn.equals("ts")) place(p, late);
                    }
                    case 'S' -> {
                        if (!p.equals("css") && !p.equals("ts")) return "a line of its list of the files Node loaded cannot be read";
                        standIn = p;
                    }
                    case 'E' -> standIn = null;
                    case 'X' -> refused(p);
                    case 'M' -> missing.add(p);
                    case 'P', 'B' -> {
                    }
                    default -> {
                        return "a line of its list of the files Node loaded cannot be read";
                    }
                }
            }
            return null;
        }

        // The text of a line of the list after its kind, or null where it is none.
        private static Object json(String line) {
            try {
                return line.length() > 2 && line.charAt(1) == ' ' ? sdlc.util.Json.parseStrict(line.substring(2)) : null;
            } catch (RuntimeException e) {
                return null;
            }
        }

        // A file of the working folder that Node was asked for and the hook refused: it did not run, and Vitest gave no account after it.
        private void refused(String file) {
            Path root = real(Ctx.root.toString()), p = Path.of(file).normalize();
            String rel = p.startsWith(root) ? root.relativize(p).toString().replace('\\', '/') : file;
            if (changed.contains(rel)) violated.add(rel + " (Vitest, started on the code before the change, asked for this file, which the change touches: the check "
                    + "refused it, so it did not run)");
            else unknown.add(rel + " (Vitest, started on the code before the change, asked for this file of the working folder" + (p.startsWith(root) && tracked(rel) ? ""
                    : ", where git does not track it") + ": the check refused it, so Vitest gave no account of what it reads after it)");
        }

        // The reason the report is no report, or null once its paths are placed.
        String read(Path json, Path failure, String where, String project) {
            Map<String, Object> top;
            List<Map<String, Object>> configs = new ArrayList<>();
            List<String> required;
            Map<String, Object> tsconfigs;
            try {
                if (!Files.isRegularFile(json, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                    String why = failed(failure);
                    return (why == null ? "it wrote no account (it ended before it wrote one)" : "it failed: " + why) + missed();
                }
                if (Files.size(json) > MAX_BYTES) return "its account is larger than " + (MAX_BYTES >> 20) + " MB";
                top = sdlc.util.Json.map(sdlc.util.Json.parseStrict(Files.readString(json)));
                if (!(top.get("version") instanceof String) || !(top.get("projects") instanceof List<?> projects) || projects.isEmpty()) return "its account has no version or no projects";
                Map<String, Object> first = config(top.get("top"));
                if (!(first.get("graph") instanceof List<?>) || !(first.get("cache") instanceof List<?>)) return "its account lacks the modules Vitest's own loader holds";
                configs.add(first);
                for (Object p : projects) {
                    Map<String, Object> c = config(p);
                    if (!(c.get("own") instanceof Boolean own)) return "its account does not say whether a project has a loader of its own";
                    // The check's plugin stands on the root server only: a project's own loader must not have loaded anything yet.
                    if (own && (!(c.get("graph") instanceof List<?> graph) || !graph.isEmpty() || !(c.get("cache") instanceof List<?> cache) || !cache.isEmpty())) {
                        return "the project of " + c.get("root") + " has a loader of its own that holds modules, which the check's plugin does not see";
                    }
                    if (!(c.get("late") instanceof List<?> late) || !late.stream().allMatch(Reading::wellFormed)) {
                        return "its account does not say what Vitest resolves only when it runs a test";
                    }
                    if (!c.containsKey("css") || !(c.get("css") == null || c.get("css") instanceof String)) {
                        return "its account does not say whether Vite loaded its PostCSS configuration";
                    }
                    configs.add(c);
                }
                required = strings(top.get("required"));
                if (!(top.get("tsconfig") instanceof Map<?, ?> folders) || !folders.values().stream().allMatch(v -> v == null || v instanceof String
                        || v instanceof Map<?, ?> b && b.size() == 2 && b.get("code") instanceof String code && code.matches("[A-Z][A-Z_]{0,39}")
                        && b.get("file") instanceof String file && Path.of(file).isAbsolute()) || top.containsKey("vite") && !(top.get("vite") instanceof String)) {
                    return "its account does not say whether Vite read the tsconfig.json of each folder";
                }
                tsconfigs = sdlc.util.Json.map(folders);
            } catch (IOException | RuntimeException e) {
                return "its account cannot be read (" + e.getMessage() + ")";
            }
            for (Map<String, Object> c : configs) {
                if (c.get("configFile") instanceof String file && !real(file).startsWith(pure)) {
                    unknown.add(where + " (Vitest, started there on the code before the change, took the configuration " + file
                            + ", which is outside the copy of the repository it was started in: this check does not believe that account)");
                    return null;
                }
            }
            if (top.get("workspaceFile") instanceof String file) place(file, "Vitest takes it as its workspace file");
            for (Map<String, Object> c : configs) {
                if (c.get("configFile") instanceof String file) place(file, "Vitest takes it as its configuration file");
                for (String dep : strings(c.get("dependencies"))) if (!dep.equals(c.get("configFile"))) place(dep, "Vitest's configuration imports it");
                Map<String, Object> named = sdlc.util.Json.map(c.get("named"));
                for (Map.Entry<String, Object> e : named.entrySet()) {
                    List<String> values = e.getValue() instanceof String one ? List.of(one) : strings(e.getValue());
                    for (String v : values) {
                        if (Path.of(v).isAbsolute()) place(v, "Vitest loads it with " + e.getKey());
                        else if (RESOLVED.contains(e.getKey())) unknown.add(v + " (Vitest names it with " + e.getKey() + " and did not resolve it to a path: this check cannot place it)");
                    }
                }
                if (c.get("late") instanceof List<?> late) for (Object o : late) late(sdlc.util.Json.map(o), where);
                if (c.get("css") instanceof String why) unknown.add(where + " (Vite loads its PostCSS configuration, and what that loads, only when it transforms CSS in "
                        + "the test runs, and the check could not have it load them while Vitest started: " + shown(ours(why), 300) + ")");
                for (String key : List.of("graph", "cache")) {
                    if (!c.containsKey(key)) continue;
                    for (String id : strings(c.get(key))) if (Path.of(id).isAbsolute() && !mine(id)) place(id, "Vitest's own loader holds it");
                }
            }
            for (String file : required) place(file, "Vitest's configuration loads it with require");
            // The folder of each configuration file and of each file it imports: esbuild reads the tsconfig.json chain of each when Vite bundles the
            // configuration, by itself, and only warns where it is broken.
            Map<Path, String> bundled = new java.util.LinkedHashMap<>();
            for (Map<String, Object> c : configs) {
                List<String> files = new ArrayList<>(strings(c.get("dependencies")));
                if (c.get("configFile") instanceof String file) files.add(0, file);
                for (String f : files) {
                    Path tsconfig = nearest(Path.of(f).normalize().getParent());
                    if (tsconfig != null) bundled.putIfAbsent(tsconfig, f);
                }
            }
            String vite = top.get("vite") instanceof String v ? v : null;
            for (Map.Entry<String, Object> e : tsconfigs.entrySet()) {
                Path at = Path.of(e.getKey()).normalize();
                if (e.getValue() == null && !at.startsWith(pure)) continue;
                String folder = real(e.getKey()).equals(pure) ? "the top folder" : sdlc.util.SafeOut.clean(ours(e.getKey()));
                String how = "Vite reads the tsconfig.json of this folder, and what it extends, only when it transforms TypeScript in the test runs";
                if (e.getValue() instanceof String why) {
                    unknown.add(folder + " (" + how + ", and the check could not have it read them while Vitest started: " + shown(ours(why), 300) + ")");
                } else if (!at.startsWith(pure)) {
                    unknown.add(folder + " (" + how + ", and it lies outside the copy of the code before the change: this check cannot place it)");
                } else if (e.getValue() != null && bundled.containsKey(nearest(at))) {
                    unknown.add(folder + " (" + how + "; Vite cannot read the chain in the code before the change (" + sdlc.util.Json.map(e.getValue()).get("code") + "), and "
                            + sdlc.util.SafeOut.clean(ours(bundled.get(nearest(at)))) + ", which Vite bundles as Vitest's configuration, lies under it, where esbuild reads the "
                            + "chain by itself and only warns: this check cannot measure what it reads there)");
                } else {
                    this.tsconfigs.add(new TsconfigProbe.Folder(project, pure.relativize(at).toString().replace('\\', '/'), vite));
                }
            }
            return null;
        }

        // The tsconfig.json that tsconfck takes for a file of this folder of the copy: the nearest at or above it, in the copy; null where none is.
        private Path nearest(Path folder) {
            for (Path at = folder; at != null && at.startsWith(pure); at = at.getParent()) if (Files.isRegularFile(at.resolve("tsconfig.json"))) return at.resolve("tsconfig.json");
            return null;
        }

        // An entry of what Vitest resolves only when it runs a test: a key with an option of Node, or a key with a name and the file it resolved to (or
        // null), or the folder of the package it names.
        private static boolean wellFormed(Object o) {
            if (!(o instanceof Map<?, ?> m) || !(m.get("key") instanceof String)) return false;
            if (m.containsKey("option")) return m.get("option") instanceof String && !m.containsKey("name");
            if (!(m.get("name") instanceof String)) return false;
            if (m.containsKey("folder")) return !m.containsKey("file") && m.get("folder") instanceof String f && Path.of(f).isAbsolute();
            return m.containsKey("file") && (m.get("file") == null || m.get("file") instanceof String f && Path.of(f).isAbsolute());
        }

        // The names Vitest resolves only when it runs a test, the check resolved them as Vitest does: each file is placed; a name that resolved to none, or an
        // option of Node that is not harmless, is unknown.
        private void late(Map<String, Object> e, String where) {
            String key = sdlc.util.SafeOut.clean((String) e.get("key"));
            if (e.get("option") instanceof String option) {
                if (!harmless(option)) unknown.add(where + " (Vitest starts its workers with " + shown(option) + ", from " + key + ", and this check lets through only "
                        + "options that cannot name code: it cannot place what they load)");
                return;
            }
            boolean preload = key.endsWith("execArgv") || key.endsWith("env.NODE_OPTIONS");
            String what = preload ? "Vitest's workers load it first, by " + key : "Vitest loads it with " + key;
            if (e.get("folder") instanceof String folder) whole(folder, sdlc.util.SafeOut.clean((String) e.get("name")), key);
            else if (e.get("file") instanceof String file) place(file, what);
            else unknown.add(shown((String) e.get("name")) + " (" + what + (preload ? "" : " when it runs a test") + ", and the check could not resolve it to a path: "
                    + "this check cannot place it)");
        }

        // The folder of a package that Vitest's workers load first by its name, as the start found it: Node takes the file that the package's exports
        // give for the conditions it resolves with, so each changed file in the folder counts. The folder of an installed package is not counted.
        private void whole(String reported, String name, String key) {
            String what = "in the folder of the package " + name + ", which Vitest's workers load first, by " + key + ": which of its files Node takes depends on "
                    + "the conditions it resolves with, so each counts, " + BY;
            Path root = real(Ctx.root.toString());
            for (Path p : new LinkedHashSet<>(List.of(Path.of(reported).normalize(), real(reported)))) {
                boolean copy = p.startsWith(pure);
                if (!copy && !p.startsWith(root)) {
                    if (!installed(p)) unknown.add(name + " (Vitest's workers load it first, by " + key + ", from " + reported + ", which is outside the repository and "
                            + "outside any node_modules folder: this check cannot place it)");
                    continue;
                }
                Path relative = (copy ? pure : root).relativize(p);
                if (installed(relative)) continue;
                String rel = relative.toString().replace('\\', '/');
                boolean touched = false;
                for (String c : changed) {
                    if (rel.isEmpty() || c.startsWith(rel + "/")) {
                        violated.add(c + " (" + what + ")");
                        touched = true;
                    }
                }
                if (!copy && !touched) unknown.add(rel + " (the folder of the package " + name + ", which Vitest's workers load first, by " + key + ", " + BY
                        + ", is a folder of the working folder, outside the copy of the code before the change)");
            }
        }

        // The first line of the error that ended Vitest, as the start wrote it, with the copy's paths as the repository's; null where it wrote none.
        private String failed(Path failure) {
            try {
                if (!Files.isRegularFile(failure, java.nio.file.LinkOption.NOFOLLOW_LINKS) || Files.size(failure) > MAX_BYTES) return null;
                String line = ours(Files.readString(failure).lines().findFirst().orElse(""));
                if (line.codePointCount(0, line.length()) > 300) line = line.substring(0, line.offsetByCodePoints(0, 300)) + "...";
                return line.isBlank() ? null : sdlc.util.SafeOut.clean(line);
            } catch (IOException | RuntimeException e) {
                return null;
            }
        }

        // A line of Vitest's or Vite's, with the copy's paths as the repository's.
        private String ours(String line) {
            return asRepository(line, pure.toString(), java.io.File.separatorChar);
        }

        // The files Node could not find on the way, as the copy has them: a package of the repository whose entry the commit does not hold.
        private String missed() {
            Set<String> files = new TreeSet<>();
            for (String message : missing) {
                for (String quoted : quotedPaths(message, java.io.File.separatorChar == '\\')) {
                    Path p;
                    try {
                        p = existing(Path.of(quoted).normalize());
                    } catch (java.nio.file.InvalidPathException e) {
                        continue;
                    }
                    if (p.startsWith(pure) && !installed(pure.relativize(p))) files.add(pure.relativize(p).toString().replace('\\', '/'));
                }
            }
            return files.isEmpty() ? "" : "; Node could not find " + String.join(", ", files) + " in the copy of the code before the change";
        }

        // The path with its longest part that exists read to its real path.
        private static Path existing(Path p) {
            Path at = p, rest = Path.of("");
            while (at != null && !Files.exists(at)) {
                Path name = at.getFileName();
                if (name == null) return p;
                rest = name.resolve(rest);
                at = at.getParent();
            }
            return at == null ? p : real(at.toString()).resolve(rest).normalize();
        }

        private boolean mine(String path) {
            return own != null && real(path).startsWith(own);
        }

        private static Map<String, Object> config(Object o) {
            Map<String, Object> c = sdlc.util.Json.map(o);
            if (!(c.get("root") instanceof String root) || !Path.of(root).isAbsolute() || !c.containsKey("configFile") || !(c.get("dependencies") instanceof List<?>)
                    || !(c.get("named") instanceof Map<?, ?> named) || !(named.get("setupFiles") instanceof List<?>) || !(named.get("globalSetup") instanceof List<?>)) {
                throw new IllegalArgumentException("a configuration without its root, its file, what it imports or its setup files");
            }
            return c;
        }

        private static List<String> strings(Object o) {
            if (!(o instanceof List<?> list)) throw new IllegalArgumentException("a list that is not one");
            List<String> out = new ArrayList<>();
            for (Object x : list) {
                if (!(x instanceof String s)) throw new IllegalArgumentException("a path that is not text");
                out.add(s);
            }
            return out;
        }

        // A reported path as the repository has it: in the copy, its relative path; in the working folder (a package of the repository that
        // node_modules links to), its path there, which the start should not have reached. A path in an installed package is not counted.
        private void place(String reported, String what) {
            Path given = Path.of(reported).normalize();
            Set<Path> ways = new LinkedHashSet<>(List.of(given, real(reported)));
            Path root = real(Ctx.root.toString());
            for (Path p : ways) {
                boolean copy = p.startsWith(pure);
                if (!copy && !p.startsWith(root)) {
                    if (!installed(p)) unknown.add(reported + " (" + what + ", " + BY + ", and it is outside the repository and outside any node_modules "
                            + "folder: this check cannot place it)");
                    continue;
                }
                Path relative = (copy ? pure : root).relativize(p);
                if (installed(relative)) continue;
                String rel = relative.toString().replace('\\', '/');
                if (Files.isDirectory(p)) {
                    if (changed.stream().anyMatch(c -> rel.isEmpty() || c.startsWith(rel + "/"))) unknown.add((rel.isEmpty() ? "the top folder" : rel) + " (" + what + ", " + BY
                            + ", and it is a folder in which the change touches files: this check does not know which of them Vitest loads)");
                    else if (!copy) unknown.add(rel + " (" + what + ", " + BY + ", and it is a folder of the working folder, outside the copy of the code before the change)");
                    continue;
                }
                if (changed.contains(rel)) violated.add(rel + " (" + what + ", " + BY + ")");
                else if (!copy && !tracked(rel)) unknown.add(rel + " (" + what + ", " + BY + ", from the working folder, where git does not track it)");
                else if (!copy) unknown.add(rel + " (" + what + ", " + BY + ", from the working folder and not from the copy of the code before the change: this check "
                        + "does not know what else Vitest read there)");
            }
        }

        static Path real(String path) {
            Path p = Path.of(path).normalize();
            try {
                return p.toRealPath();
            } catch (IOException | RuntimeException e) {
                return p;
            }
        }

        static boolean installed(Path p) {
            for (Path part : p) if (part.toString().equals("node_modules")) return true;
            return false;
        }

        private static boolean tracked(String rel) {
            Proc p = Proc.run(Ctx.root, "git", "ls-files", "-z", "--", ":(literal)" + rel);
            return p.ok() && !p.out().isEmpty();
        }
    }
}
