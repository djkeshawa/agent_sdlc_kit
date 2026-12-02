package sdlc.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

import sdlc.util.Http;
import sdlc.util.Proc;

public final class Ctx {
    public static final boolean WINDOWS = Proc.WINDOWS;
    public static Path root;
    public static Config cfg;
    private static Map<String, String> secrets;

    private Ctx() {}

    public static void init(Path start) throws IOException {
        init(start, true);
    }

    // For a command that must not read the checkout's own settings: the defaults stand until it reads trusted ones.
    public static void initWithoutSettings(Path start) throws IOException {
        init(start, false);
    }

    private static void init(Path start, boolean settings) throws IOException {
        root = gitRoot(start);
        cfg = settings ? Config.load(root.resolve(".agent/sdlc.yml")) : Config.parse("stack: java-maven\n");
        secrets = null;
        Http.proxy = () -> secret("HTTPS_PROXY", secret("https_proxy", ""));
        Http.allowPlainHttp = cfg.bool("guard.allowPlainHttp", false);
    }

    static Path gitRoot(Path start) {
        Proc p = Proc.run(start, "git", "rev-parse", "--show-toplevel");
        return p.ok() ? Path.of(p.out().trim()) : start.toAbsolutePath();
    }

    public static Path work(String... parts) {
        Path p = root.resolve(".sdlc");
        for (String part : parts) p = p.resolve(part);
        return p;
    }

    public static String secret(String key, String fallback) {
        if (secrets == null) secrets = loadSecrets();
        String v = secrets.get(key);
        return v == null || v.isBlank() ? fallback : v.trim();
    }

    public static String need(String key, String hint) {
        String v = secret(key, "");
        if (v.isBlank()) throw new UsageException(key + " is not set. Put it in .agent/local.env (" + hint + ").");
        return v;
    }

    private static Map<String, String> loadSecrets() {
        Map<String, String> out = new LinkedHashMap<>();
        Path f = root == null ? null : root.resolve(".agent/local.env");
        if (f != null && Files.exists(f)) {
            try {
                for (String line : Files.readAllLines(f)) {
                    String t = line.trim();
                    if (t.isEmpty() || t.startsWith("#") || !t.contains("=")) continue;
                    String k = t.substring(0, t.indexOf('=')).trim().replaceFirst("^export\\s+", "");
                    String v = t.substring(t.indexOf('=') + 1).trim();
                    if (v.length() >= 2 && (v.startsWith("\"") && v.endsWith("\"") || v.startsWith("'") && v.endsWith("'"))) v = v.substring(1, v.length() - 1);
                    out.put(k, v);
                }
            } catch (IOException ignored) {
            }
        }
        System.getenv().forEach((k, v) -> {
            if (!v.isBlank()) out.put(k, v);
        });
        return out;
    }

    public static String javaBinary() {
        Path java = Path.of(System.getProperty("java.home"), "bin", WINDOWS ? "java.exe" : "java");
        return Files.exists(java) ? java.toString() : "java";
    }

    public static String rel(Path p) {
        return root.relativize(p.toAbsolutePath().normalize()).toString().replace('\\', '/');
    }
}
