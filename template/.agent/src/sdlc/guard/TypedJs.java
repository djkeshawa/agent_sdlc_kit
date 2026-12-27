package sdlc.guard;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

import sdlc.guard.TypedWords.Code;
import sdlc.guard.TypedWords.Unsure;
import sdlc.guard.TypedWords.Word;

// node - <<'EOF'. In JavaScript an object's class leads to a function that runs any text ([].constructor.constructor), and x[name] reads a member by a
// name nobody sees. So a member stands behind a dot and is on a list, and [ ] behind a value holds a number.
final class TypedJs extends TypedCode {
    private static Set<String> words(String text) {
        return Set.of(text.strip().split("\\s+"));
    }

    private static final Set<String> KEYWORDS = words("""
            const let var function return if else for of in while do break continue new typeof throw true false null undefined try catch finally switch case default instanceof""");
    // What Node gives a program before it names anything: its own objects, and its modules, which a program from the input finds as names
    private static final Set<String> HOST = words("""
            AbortController AbortSignal AggregateError ArrayBuffer AsyncDisposableStack Atomics BigInt BigInt64Array BigUint64Array Blob BroadcastChannel Buffer ByteLengthQueuingStrategy
            CloseEvent CompressionStream CountQueuingStrategy Crypto CryptoKey CustomEvent DOMException DataView DecompressionStream DisposableStack ErrorEvent EvalError Event EventSource
            EventTarget File FinalizationRegistry Float16Array Float32Array Float64Array FormData Function Headers Int16Array Int32Array Int8Array Intl Iterator MessageChannel MessageEvent
            MessagePort Navigator Object Performance PerformanceEntry PerformanceMark PerformanceMeasure PerformanceObserver PerformanceObserverEntryList PerformanceResourceTiming Promise
            Proxy QuotaExceededError ReadableByteStreamController ReadableStream ReadableStreamBYOBReader ReadableStreamBYOBRequest ReadableStreamDefaultController
            ReadableStreamDefaultReader ReferenceError Reflect Request Response SharedArrayBuffer Storage SubtleCrypto SuppressedError Symbol SyntaxError Temporal TextDecoder
            TextDecoderStream TextEncoder TextEncoderStream TransformStream TransformStreamDefaultController URIError URL URLPattern URLSearchParams Uint16Array Uint32Array Uint8Array
            Uint8ClampedArray WeakMap WeakRef WeakSet WebAssembly WebSocket WritableStream WritableStreamDefaultController WritableStreamDefaultWriter __dirname __filename arguments assert
            async async_hooks atob await btoa buffer child_process class clearImmediate clearInterval clearTimeout cluster constants constructor crypto debugger delete dgram
            diagnostics_channel dns domain enum escape eval events exports export extends fetch global globalThis http http2 https import inspector lambda localStorage module navigator net
            os perf_hooks performance process prototype punycode querystring queueMicrotask readline repl require sessionStorage setImmediate setInterval setTimeout sqlite stream
            string_decoder structuredClone super sys test this timers tls trace_events tty unescape url util v8 vm void wasi with worker_threads yield zlib""");
    private static final Set<String> GLOBALS = words("console JSON Math String Number Boolean Array Map Set Date RegExp Error RangeError TypeError parseInt parseFloat isNaN isFinite NaN Infinity");
    private static final Set<String> NEW = words("Map Set Array Date RegExp Error RangeError TypeError");
    private static final Set<String> THINGS = words("true false null undefined");
    private static final Set<String> READS = words("readFileSync existsSync"), WRITES = words("writeFileSync appendFileSync mkdirSync");
    private static final Set<String> MEMBERS = words("""
            replace replaceAll split join slice substring trim trimStart trimEnd indexOf lastIndexOf includes startsWith endsWith toUpperCase toLowerCase padStart padEnd repeat charAt
            charCodeAt codePointAt concat match matchAll search test exec length localeCompare push pop shift unshift splice sort reverse map filter reduce forEach some every find
            findIndex flat flatMap fill at from isArray of has get set add clear size keys values entries parse stringify log error warn max min floor ceil round trunc abs pow sqrt
            toString toFixed isInteger isSafeInteger MAX_SAFE_INTEGER message encoding recursive flag index input groups basename dirname extname sep""");
    private static final Set<String> CHANGES = words("push pop shift unshift splice sort reverse fill set add clear");
    private static final Set<String> MODULES = words("fs node:fs path node:path");

    private int paths; // how often the program loads the module under the name path

    TypedJs(Guard g) {
        super(g, true);
    }

    @Override
    void read() {
        for (Code c : codes) for (int i = 0; i < c.size(); i++) bindings(c, i);
        settle();
        if (given.keySet().stream().anyMatch(KEYWORDS::contains)) throw new Unsure("gives a word of the language a value");
        for (Code c : codes) for (int i = 0; i < c.size(); i++) word(c, i);
    }

    // ---- names

    private void bindings(Code c, int i) {
        Word w = c.at(i);
        if (w.named("import")) {
            modules(c, i);
        } else if (w.named("function")) {
            int open = c.at(i + 1).is("(") ? i + 1 : i + 2;
            if (!c.at(open).is("(") || open == i + 2 && c.at(i + 1).kind() != 'a') throw new Unsure("has a function the guard cannot read");
            String name = open == i + 2 ? c.at(i + 1).text() : null;
            if (name != null) {
                unknown(name);
                functions.merge(name, 1, Integer::sum);
            }
            arguments(c, open + 1, c.match()[open], name);
        } else if (w.is("=>")) {
            boolean many = c.at(i - 1).is(")");
            int from = many ? c.match()[i - 1] : i - 1;
            boolean named = c.at(from - 1).is("=") && c.at(from - 2).kind() == 'a' && (c.at(from - 3).named("const") || c.at(from - 3).named("let"));
            String name = named ? c.at(from - 2).text() : null;
            if (named) functions.merge(name, 1, Integer::sum);
            int inside = c.inside()[from];
            // names.forEach((name) => ...)
            boolean each = !named && inside == from - 1 && c.at(inside - 1).named("forEach") && c.at(inside - 2).is(".");
            if (each) {
                List<int[]> names = split(c, many ? from + 1 : from, many ? i - 1 : i, ",");
                int start = c.closes(inside - 3) ? c.match()[inside - 3] : inside - 3;
                boolean whole = !c.at(start - 1).is(".") && !TypedWords.value(c.at(start - 1)); // not x.names.forEach, names(x).forEach
                target(c, names.get(0)[0], names.get(0)[1], () -> whole ? each(value(c, start, inside - 2)) : UNKNOWN);
                for (int[] n : names.subList(1, names.size())) target(c, n[0], n[1], () -> UNKNOWN);
            } else {
                arguments(c, many ? from + 1 : from, many ? i - 1 : i, name);
            }
        } else if (w.named("catch") && c.at(i + 1).is("(")) {
            target(c, i + 2, c.match()[i + 1], () -> UNKNOWN);
        } else if (w.named("of") || w.named("in")) {
            int loop = c.inside()[i], from = loop + 1;
            if (loop < 0 || !c.at(loop).is("(") || !c.at(loop - 1).named("for")) {
                if (w.named("of")) throw new Unsure("uses `of` in a way the guard cannot follow");
                return;
            }
            if (declares(c.at(from))) from++;
            target(c, from, i, w.named("in") ? () -> UNKNOWN : () -> each(value(c, i + 1, c.match()[loop])));
        } else if (w.is("=")) {
            int end = end(c, i + 1), start = c.at(i - 1).is("]") || c.at(i - 1).is("}") ? c.match()[i - 1] : i - 1;
            boolean made = declares(c.at(start - 1));
            if (c.at(start).named("path") && start == i - 1 && end == i + 5 && c.at(i + 1).named("require")) paths++;
            if (c.at(i - 1).is("]") && TypedWords.value(c.at(start - 1)) && !made) change(c, start - 1); // names[0] = x
            else if (start == i - 1 && c.at(start).kind() == 'a' && !c.at(start - 1).is(".")) {
                // a = b = []: two names for one list; a value is all of what stands there only up to a sign that ends it
                if (made && ends(c, end)) gives(c.at(start).text(), c, i + 1, end);
                else hands(c.at(start).text(), () -> value(c, i + 1, end));
            } else target(c, start, i, () -> value(c, i + 1, end));
        } else if (w.kind() == 'o' && w.text().endsWith("=") && !Set.of("==", "===", "!=", "!==", "<=", ">=").contains(w.text())) {
            if (c.at(i - 1).is("]")) change(c, c.match()[i - 1] - 1);
            else target(c, i - 1, i, () -> UNKNOWN);
        } else if (declares(w)) {
            for (int[] one : split(c, i + 1, statement(c, i + 1), ",")) if (one[1] == one[0] + 1 && c.at(one[0]).kind() == 'a') hands(c.at(one[0]).text(), Set::of);
        } else if (c.at(i - 1).is(".") && CHANGES.contains(w.text())) {
            change(c, i - 2);
        }
    }

    private static boolean declares(Word w) {
        return w.named("const") || w.named("let") || w.named("var");
    }

    private void target(Code c, int from, int to, Supplier<Set<Value>> value) {
        List<int[]> other = split(c, from, to, "=");
        int end = other.get(0)[1]; // with a = behind it, the value it has when none is given (read as an assignment of its own)
        if (end == from + 1 && c.at(from).kind() == 'a' && !c.at(from - 1).is(".")) {
            hands(c.at(from).text(), value);
        } else if (c.at(from).is("[") && c.match()[from] == end - 1) {
            List<int[]> parts = split(c, from + 1, end - 1, ",");
            for (int k = 0; k < parts.size(); k++) {
                int[] p = parts.get(k);
                int at = k;
                if (p[0] < p[1]) target(c, p[0] + (c.at(p[0]).is("...") ? 1 : 0), p[1], c.at(p[0]).is("...") ? () -> UNKNOWN : () -> place(value.get(), at));
            }
        } else if (c.at(from).is("{") && c.match()[from] == end - 1) {
            for (int[] p : split(c, from + 1, end - 1, ",")) {
                if (p[0] >= p[1]) continue;
                int colon = colon(c, p[0], p[1]);
                target(c, colon < p[1] ? colon + 1 : p[0] + (c.at(p[0]).is("...") ? 1 : 0), p[1], () -> UNKNOWN);
            }
        } else {
            throw new Unsure("gives a value in a way the guard cannot follow");
        }
    }

    private void arguments(Code c, int from, int to, String function) {
        List<int[]> names = split(c, from, to, ",");
        for (int k = 0; k < names.size(); k++) {
            int[] p = names.get(k);
            if (p[0] >= p[1]) continue;
            int at = k;
            boolean rest = c.at(p[0]).is("...");
            target(c, p[0] + (rest ? 1 : 0), p[1], rest || function == null ? () -> UNKNOWN : () -> passed(function, at, ""));
        }
    }

    // import fs from 'node:fs', import { readFileSync, writeFileSync } from 'fs', import * as path from 'path'
    private void modules(Code c, int i) {
        int from = i + 1;
        if (c.at(from).is("{")) {
            for (int[] p : split(c, from + 1, c.match()[from], ",")) {
                if (p[0] >= p[1]) continue;
                if (p[1] != p[0] + 1) throw new Unsure("loads a module in a way the guard cannot follow");
                unknown(c.at(p[0]).text());
            }
            from = c.match()[from] + 1;
        } else {
            if (c.at(from).is("*") && c.at(from + 1).named("as")) from += 2;
            if (c.at(from).kind() != 'a') throw new Unsure("loads a module in a way the guard cannot follow");
            if (c.at(from).named("path")) paths++;
            unknown(c.at(from++).text());
        }
        boolean ends = c.at(from + 2).is(";") || from + 2 >= c.size() || c.at(from + 2).fresh() && c.at(from + 2).kind() == 'a';
        if (!c.at(from).named("from") || !module(c.at(from + 1)) || !ends || i > 0 && !c.at(i - 1).is(";") && !c.at(i).fresh()) throw new Unsure("loads a module that is not on the guard's list");
    }

    private static boolean module(Word w) {
        return w.kind() == 's' && w.parts() == null && MODULES.contains(w.text());
    }

    private void word(Code c, int i) {
        Word w = c.at(i), before = c.at(i - 1), next = c.at(i + 1);
        boolean begins = before.kind() == 'a' && KEYWORDS.contains(before.text()) && !THINGS.contains(before.text()); // return [, const [
        if (w.is("[") && !begins && (TypedWords.value(before) || before.is("}") || before.is("?."))) {
            if (before.is("?.") || c.match()[i] != i + 2 || c.at(i + 1).kind() != 'n') throw new Unsure("reads a member by a name in [ ]");
        }
        if (w.is("{") && object(c, i)) keys(c, i);
        if (w.is("{") && c.at(i - 1).is(")") && c.at(c.match()[i - 1] - 1).kind() == 'a' && !method(c, c.match()[i - 1] - 1)) throw new Unsure("has a function the guard cannot read");
        if (w.kind() != 'a') return;
        String name = w.text();
        boolean member = before.is(".") || before.is("?."), called = next.is("(");
        if (READS.contains(name) || WRITES.contains(name)) {
            if (called) file(c, split(c, i + 2, c.match()[i + 1], ","), WRITES.contains(name));
            else if (member || !taken(c, i)) throw new Unsure("hands on `" + name + "`");
        } else if (member) {
            if (!MEMBERS.contains(name)) throw new Unsure("uses `." + name + "`, which is not on the guard's list");
            if (CHANGES.contains(name) && !called) throw new Unsure("hands on `." + name + "`");
        } else if (name.equals("require")) {
            if (!called || c.match()[i + 1] != i + 3 || !module(c.at(i + 2))) throw new Unsure("loads a module that is not on the guard's list");
        } else if (name.equals("import") || (name.equals("from") || name.equals("as")) && imported(c, i)) {
            return; // read above
        } else if (KEYWORDS.contains(name)) {
            if (name.equals("new") && !NEW.contains(next.text())) throw new Unsure("makes a thing with `new` that is not on the guard's list");
        } else if (HOST.contains(name) || !given.containsKey(name) && !GLOBALS.contains(name) && !name.equals("fs") && !name.equals("path") && !key(c, i)) {
            throw new Unsure("uses `" + name + "`, which is not on the guard's list");
        }
    }

    // A read writes too, or empties the file, with { flag: 'w' }: with more than an encoding it counts as a write
    private void file(Code c, List<int[]> args, boolean write) {
        int[] how = args.size() > 1 ? args.get(1) : null;
        boolean encoding = how == null || how[0] >= how[1] || c.at(how[0]).kind() == 's' && how[1] == how[0] + 1
                || c.at(how[0]).is("{") && c.at(how[0] + 1).named("encoding") && c.at(how[0] + 3).kind() == 's' && how[1] == how[0] + 5;
        file(value(c, args.get(0)[0], args.get(0)[1]), write || !encoding);
    }

    // import x from 'fs', import * as x from 'fs': up to the text, only these words
    private static boolean imported(Code c, int i) {
        int k = i - 1;
        while (k >= 0 && (c.at(k).kind() == 'a' && !c.at(k).named("import") || c.at(k).is("*"))) k--;
        if (c.at(k).is("}")) k = c.match()[k] - 1;
        return c.at(k).named("import");
    }

    // const { readFileSync, writeFileSync } = require('fs'), import { readFileSync } from 'fs': the name the function already has
    private static boolean taken(Code c, int i) {
        int open = c.inside()[i];
        if (open < 0 || !c.at(open).is("{") || !c.at(i - 1).is("{") && !c.at(i - 1).is(",") || !c.at(i + 1).is("}") && !c.at(i + 1).is(",")) return false;
        int close = c.match()[open];
        return c.at(open - 1).named("import") || c.at(open - 1).named("const") && c.at(close + 1).is("=") && c.at(close + 2).named("require") && c.at(close + 3).is("(");
    }

    // if (...) {, for (...) {, function name(...) {: what stands before the ( when no method of an object begins
    private static boolean method(Code c, int name) {
        return List.of("if", "for", "while", "switch", "catch", "function").stream().anyMatch(c.at(name)::named) || c.at(name - 1).named("function");
    }

    // The { of an object or of the names taken from one. Where a { can only open a block, none of its words is a key.
    private static boolean object(Code c, int i) {
        Word before = c.at(i - 1);
        boolean block = i == 0 || before.is("=>") || before.is(")") || before.is(";") || before.is("{") || before.is("}") || List.of("else", "try", "catch", "finally", "do").stream().anyMatch(before::named);
        return !block;
    }

    private void keys(Code c, int open) {
        for (int[] p : split(c, open + 1, c.match()[open], ",")) {
            Word key = c.at(p[0]);
            if (p[0] >= p[1] || key.is("...") || key.kind() == 'n') continue;
            boolean word = key.kind() == 'a' || key.kind() == 's' && key.parts() == null && key.text().matches("[A-Za-z_$][A-Za-z0-9_$]*");
            if (key.kind() != 'a' && key.kind() != 's' || word && !MEMBERS.contains(key.text()) && !(key.kind() == 'a' && (READS.contains(key.text()) || WRITES.contains(key.text())) && taken(c, p[0]))) {
                throw new Unsure("has `" + key.text() + "` as a key, which is not on the guard's list");
            }
        }
    }

    private static boolean key(Code c, int i) {
        int open = c.inside()[i];
        return open >= 0 && c.at(open).is("{") && object(c, open) && (c.at(i - 1).is("{") || c.at(i - 1).is(",")) && c.at(i + 1).is(":");
    }

    // ---- values

    @Override
    boolean defines(Code c, int i) {
        return c.at(i - 1).named("function") || c.at(i + 1).is("=") && (c.at(i - 1).named("const") || c.at(i - 1).named("let"));
    }

    @Override
    boolean keyword(Code c, int[] arg) {
        return false;
    }

    // Where the value that begins here ends. Without a ; a new line ends it only where the next word cannot go on with it.
    private static int end(Code c, int from) {
        int k = from;
        while (k < c.size()) {
            Word w = c.at(k);
            if (w.is(";") || w.is(",") || c.closes(k)) return k;
            boolean goes = w.named("in") || w.named("of") || w.named("instanceof");
            if (k > from && w.fresh() && !goes && "ans".indexOf(w.kind()) >= 0 && (TypedWords.value(c.at(k - 1)) || c.at(k - 1).is("}"))) return k;
            k = c.opens(k) ? c.match()[k] + 1 : k + 1;
        }
        return k;
    }

    private static boolean ends(Code c, int end) {
        return end >= c.size() || c.at(end).is(";") || c.at(end).is(",") || c.at(end).fresh();
    }

    // To the end of a const, let or var: all its commas
    private static int statement(Code c, int from) {
        int k = end(c, from);
        while (c.at(k).is(",")) k = end(c, k + 1);
        return k;
    }

    @Override
    Set<Value> call(Code c, int from, int to) {
        // path.join('src', name)
        if (given.getOrDefault("path", List.of()).size() != paths) return UNKNOWN;
        if (!c.at(from).named("path") || !c.at(from + 1).is(".") || !c.at(from + 2).named("join") || !c.at(from + 3).is("(") || c.match()[from + 3] != to - 1) return UNKNOWN;
        Set<Value> out = null;
        for (int[] a : split(c, from + 4, to - 1, ",")) {
            if (a[0] >= a[1]) continue;
            Set<Value> one = c.at(a[0]).is("...") ? UNKNOWN : value(c, a[0], a[1]);
            out = out == null ? one : pairs(out, one, (x, y) -> x instanceof Text p && y instanceof Text q ? new Text(p.text() + "/" + q.text()) : Other.VALUE);
        }
        return out == null ? UNKNOWN : new LinkedHashSet<>(out);
    }

    @Override
    boolean fresh(Code c, int from, int to) {
        return to == from + 1 && c.at(from).kind() != 'a' || c.at(from).is("[") && c.match()[from] == to - 1 || c.at(from).named("new") && c.at(from + 2).is("(") && c.match()[from + 2] == to - 1;
    }
}
