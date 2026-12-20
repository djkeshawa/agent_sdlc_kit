package sdlc.check;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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

    static String shared(Change change, Path checkout, String project) {
        if (project == null) return null;
        List<String> packages = new ArrayList<>();
        for (Change.File f : change.files) {
            String path = f.path();
            if (!PACKAGES.matcher(path).matches()) continue;
            String dir = path.contains("/") ? path.substring(0, path.lastIndexOf('/')) : "";
            boolean above = dir.isEmpty() || project.equals(dir) || project.startsWith(dir + "/");
            boolean manifest = path.equals("package.json") || path.endsWith("/package.json");
            if (above ? !manifest || installsDiffer(change, path) : manifest && namedBy(checkout, project, change, path) && installsDiffer(change, path)) packages.add(path);
        }
        if (packages.isEmpty()) return null;
        return "the change touches what is installed (" + packages.get(0) + (packages.size() > 1 ? " and " + (packages.size() - 1) + " more" : "")
                + ") and both sides ran with the packages installed now, so the side before the change was not without all of it";
    }

    private static boolean installsDiffer(Change change, String path) {
        try {
            return !installs(change.before(path)).equals(installs(change.after(path)));
        } catch (RuntimeException e) {
            return true;
        }
    }

    private static Map<String, Object> installs(String text) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (text == null) return out;
        Map<String, Object> json = Json.map(Json.parse(text));
        for (String key : json.keySet()) if (DEPENDENCIES.contains(key) || OTHER_INSTALLS.contains(key)) out.put(key, json.get(key));
        return out;
    }

    private static boolean namedBy(Path checkout, String project, Change change, String path) {
        try {
            String text = change.after(path);
            if (text == null) text = change.before(path);
            String name = text == null ? "" : Json.str(Json.parse(text), "name");
            if (name == null || name.isBlank()) return false;
            Map<String, Object> mine = Json.map(Json.parse(Files.readString(checkout.resolve(project).resolve("package.json"))));
            for (String list : DEPENDENCIES) {
                if (mine.get(list) instanceof Map<?, ?> packages && packages.containsKey(name)) return true;
            }
            for (String list : List.of("bundledDependencies", "bundleDependencies")) {
                if (mine.get(list) instanceof List<?> packages && packages.contains(name)) return true;
            }
            return false;
        } catch (IOException | RuntimeException e) {
            return true;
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
        for (String dir = project; ; dir = dir.contains("/") ? dir.substring(0, dir.lastIndexOf('/')) : "") {
            out.add(dir);
            if (dir.isEmpty()) return out;
        }
    }
}
