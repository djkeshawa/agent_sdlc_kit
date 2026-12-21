package sdlc.check;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Pattern;

import sdlc.core.Ctx;
import sdlc.util.Json;

/** Link the project's installed dependencies in a scratch checkout and account for changes to them. */
final class NodePackages {
    private NodePackages() {}

    private static final Pattern PACKAGES = Pattern.compile("(^|.*/)(package\\.json|package-lock\\.json|npm-shrinkwrap\\.json|yarn\\.lock|pnpm-lock\\.yaml|pnpm-workspace\\.yaml|bun\\.lockb?|\\.npmrc|\\.yarnrc(\\.yml)?|\\.pnpmfile\\.cjs)$");

    static final List<String> DEPENDENCIES = List.of("dependencies", "devDependencies", "peerDependencies", "optionalDependencies");
    private static final List<String> OTHER_INSTALLS = List.of("bundledDependencies",
            "bundleDependencies", "overrides", "resolutions", "workspaces", "pnpm", "packageManager");

    static boolean isManifest(String path) {
        return path.equals("package.json") || path.endsWith("/package.json");
    }

    // A build can change its checkout. Read each changed manifest once per side and share the warning
    // among tests in the same project for this comparison only.
    static Function<String, String> shared(Change change, Path checkout, Function<String, String> project) {
        var manifests = change.prefetch(NodePackages::isManifest);
        Map<String, String> changes = new LinkedHashMap<>();
        for (Change.File f : change.files) {
            String path = f.path();
            if (!PACKAGES.matcher(path).matches()) continue;
            if (!isManifest(path)) {
                changes.put(path, "");
                continue;
            }
            Manifest before = read(change, manifests, change.base, path), after = read(change, manifests, change.head, path);
            if (before.installs != null && before.installs.equals(after.installs)) continue;
            changes.put(path, (after == Manifest.MISSING ? before : after).name);
        }
        if (changes.isEmpty()) return file -> null;
        Map<String, String> warnings = new LinkedHashMap<>();
        return file -> {
            String dir = project.apply(file);
            if (dir == null) return null;
            if (!warnings.containsKey(dir)) warnings.put(dir, warning(checkout, dir, changes));
            return warnings.get(dir);
        };
    }

    private record Manifest(String name, Map<String, Object> installs) {
        static final Manifest MISSING = new Manifest("", Map.of());
    }

    private static Manifest read(Change change, Map<String, String> manifests, String tree, String path) {
        try {
            String text = change.read(manifests, tree, path);
            if (text == null) return Manifest.MISSING;
            Map<String, Object> json = Json.map(Json.parse(text));
            String name = Json.str(json, "name");
            json.keySet().removeIf(key -> !DEPENDENCIES.contains(key) && !OTHER_INSTALLS.contains(key));
            return new Manifest(name, json);
        } catch (RuntimeException e) {
            return new Manifest(null, null); // An unreadable manifest cannot rule out a shared install.
        }
    }

    private static String warning(Path checkout, String project, Map<String, String> changes) {
        List<String> packages = new ArrayList<>();
        Predicate<String> uses = null;
        for (Map.Entry<String, String> e : changes.entrySet()) {
            String dir = BuildTrees.folder(e.getKey()), name = e.getValue();
            boolean above = dir.isEmpty() || project.equals(dir) || project.startsWith(dir + "/");
            if (!above && name != null) {
                if (name.isBlank()) continue;
                if (uses == null) uses = dependencies(checkout.resolve(project));
                if (!uses.test(name)) continue;
            }
            packages.add(e.getKey());
        }
        if (packages.isEmpty()) return null;
        return "the change touches what is installed (" + packages.get(0) + (packages.size() > 1 ? " and " + (packages.size() - 1) + " more" : "")
                + ") and both sides ran with the packages installed now, so the side before the change was not without all of it";
    }

    private static Predicate<String> dependencies(Path project) {
        try {
            Map<String, Object> mine = Json.map(Json.parse(Files.readString(project.resolve("package.json"))));
            Set<String> names = new HashSet<>();
            for (String section : DEPENDENCIES) names.addAll(Json.map(mine.get(section)).keySet());
            for (String section : List.of("bundledDependencies", "bundleDependencies")) {
                for (Object name : Json.list(mine.get(section))) if (name instanceof String n) names.add(n);
            }
            return names::contains;
        } catch (IOException | RuntimeException e) {
            return name -> true;
        }
    }

    static Path dependencies(Path checkout, String project, String executable) {
        Path entry = null;
        for (String dir : folders(project)) {
            Path real = Ctx.root.resolve(dir).resolve("node_modules");
            Path link = checkout.resolve(dir).resolve("node_modules");
            if (Files.isDirectory(real)) {
                try {
                    if (!Files.exists(link, java.nio.file.LinkOption.NOFOLLOW_LINKS)) Files.createSymbolicLink(link, real);
                } catch (IOException | UnsupportedOperationException e) {
                    return null;
                }
                Path candidate = real.resolve(executable);
                if (entry == null && Files.isRegularFile(candidate)) entry = link.resolve(executable);
            }
        }
        return entry;
    }

    // The folders whose node_modules a test run of the project links, and only these: the project's folder and each folder above it.
    static List<String> folders(String project) {
        List<String> out = new ArrayList<>();
        for (String dir = project; ; dir = BuildTrees.folder(dir)) {
            out.add(dir);
            if (dir.isEmpty()) return out;
        }
    }
}
