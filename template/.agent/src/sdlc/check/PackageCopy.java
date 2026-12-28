package sdlc.check;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import sdlc.core.Ctx;
import sdlc.core.UsageException;
import sdlc.util.Fs;
import sdlc.util.SafeOut;

/**
 * The installed Node packages of the project as real files in a copy of it, so that no build and no test that writes into a package reaches
 * the project's own. A link among them leads to the same place in the copy. What it cannot copy so, it refuses before anything runs.
 */
public final class PackageCopy {
    // Seams of the self tests
    public static volatile int maxFiles = 300_000;
    public static volatile long maxBytes = 2L << 30, spare = 1L << 30;

    private static final String NOT_RUN = " Without a copy a build or a test could change them, so nothing was run.";
    // The copies made so. Nothing may link the project's packages into one, also after a build that removed what was copied.
    private static final Set<Path> COPIES = ConcurrentHashMap.newKeySet();

    private record Item(Path from, Path to) {}

    private final List<Item> dirs = new ArrayList<>(), files = new ArrayList<>(), links = new ArrayList<>();
    private final Map<Path, Path> places = new LinkedHashMap<>();
    private final Runnable goOn;
    private final AtomicLong bytes = new AtomicLong();

    private PackageCopy(Runnable goOn) {
        this.goOn = goOn;
    }

    static boolean owns(Path checkout) {
        return COPIES.contains(checkout);
    }

    /** goOn: asked all the time, and throws where somebody stopped the program. */
    static void make(Path checkout, Collection<String> folders, Runnable goOn) {
        COPIES.add(checkout);
        PackageCopy copy = new PackageCopy(goOn);
        try {
            Path root = Ctx.root.toRealPath();
            Map<Path, Path> linked = new LinkedHashMap<>();
            for (String dir : folders) {
                Path from = Ctx.root.resolve(dir).resolve("node_modules"), to = checkout.resolve(dir).resolve("node_modules");
                if (!Files.isDirectory(from) || !Files.isDirectory(checkout.resolve(dir)) || Files.exists(to, LinkOption.NOFOLLOW_LINKS)) continue;
                Path real = from.toRealPath();
                if (Files.isSymbolicLink(from) && real.startsWith(root)) linked.put(from, to);
                else {
                    copy.places.put(real, to);
                    copy.read(real, to);
                }
            }
            for (var e : linked.entrySet()) { // to another of these folders, or to one that Git may not know
                Path real = e.getKey().toRealPath();
                if (copy.places.keySet().stream().anyMatch(real::startsWith)) copy.links.add(new Item(e.getKey(), e.getValue()));
                else {
                    copy.places.put(real, e.getValue());
                    copy.read(real, e.getValue());
                }
            }
            copy.places.put(root, checkout); // the last one asked: packages lie below it
            if (Files.getFileStore(checkout).getUsableSpace() < copy.bytes.get() + spare) {
                throw new UsageException("The temporary folder has too little space for a copy of your installed packages (" + (copy.bytes.get() >> 20) + " MB and 1 GB to spare)." + NOT_RUN);
            }
            copy.write();
        } catch (IOException e) {
            throw new UsageException("Your installed packages cannot be copied (" + SafeOut.oneLine(e.toString()) + ")." + NOT_RUN);
        }
    }

    private void read(Path from, Path to) throws IOException {
        goOn.run();
        dirs.add(new Item(from, to));
        for (Path p : Fs.children(from)) {
            BasicFileAttributes a = Files.readAttributes(p, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            Item item = new Item(p, to.resolve(p.getFileName()));
            if (a.isSymbolicLink() || a.isDirectory() && a.isOther()) links.add(item); // the second: a junction of Windows
            else if (a.isDirectory()) read(p, item.to);
            else if (a.isRegularFile()) {
                files.add(item);
                bytes.addAndGet(a.size());
            }
            if (files.size() > maxFiles || bytes.get() > maxBytes) {
                throw new UsageException("Your installed packages are larger than I copy (" + maxFiles + " files, " + (maxBytes >> 20) + " MB)." + NOT_RUN);
            }
        }
    }

    private void write() throws IOException {
        Map<Path, Path> targets = new LinkedHashMap<>();
        for (Item link : links) targets.put(link.to, target(link.from));
        for (Item d : dirs) Files.createDirectory(d.to);
        AtomicReference<Exception> failed = new AtomicReference<>();
        files.parallelStream().forEach(f -> {
            if (failed.get() != null) return;
            try {
                goOn.run();
                Files.copy(f.from, f.to, StandardCopyOption.COPY_ATTRIBUTES);
            } catch (IOException | RuntimeException e) {
                failed.compareAndSet(null, e);
            }
        });
        if (failed.get() instanceof IOException e) throw e;
        if (failed.get() instanceof RuntimeException e) throw e;
        for (var link : targets.entrySet()) if (link.getValue() != null) Files.createSymbolicLink(link.getKey(), link.getValue());
    }

    // The place in the copy where a link leads, or null where it leads to nothing.
    private Path target(Path link) throws IOException {
        boolean there = Files.exists(link);
        Path to = there ? link.toRealPath() : link.resolveSibling(Files.readSymbolicLink(link)).normalize();
        for (var place : places.entrySet()) if (to.startsWith(place.getKey())) return place.getValue().resolve(place.getKey().relativize(to));
        if (!there) return null;
        throw new UsageException("The installed package " + SafeOut.oneLine(Fs.name(link)) + " is a link to a folder outside this project. A build or a test could change that folder, so nothing was run.");
    }
}
