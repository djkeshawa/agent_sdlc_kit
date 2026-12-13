package sdlc.check;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

import sdlc.core.Ctx;
import sdlc.util.Fs;

/** Exercise the packaged scan against a disposable repository, even when launched in another checkout. */
final class PilotDemo {
    private PilotDemo() {}

    static int run() throws IOException {
        Path tmp = Files.createTempDirectory("sdlc-pilot-").toRealPath();
        try {
            Path repo = Files.createDirectory(tmp.resolve("example"));
            Path jar = Path.of(Pilot.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            command(repo, 0, "git", "init", "-q", "--template=", "-b", "main");
            Path test = repo.resolve("ShippingTest.java");
            String original = "class ShippingTest {\n    @Test void shipsAtThreshold() { assertTrue(freeShipping(50)); }\n}\n";
            Files.writeString(test, original);
            command(repo, 0, "git", "add", "ShippingTest.java");
            command(repo, 0, "git", "-c", "user.name=Demo", "-c", "user.email=demo@example.invalid", "commit", "-qm", "Example");
            System.out.println("1. A patch disables an existing shipping test. Expect REVIEW.");
            Files.writeString(test, original.replace("@Test", "@Disabled\n    @Test"));
            command(repo, 1, Ctx.javaBinary(), "-jar", jar.toString(), "scan", "HEAD");
            System.out.println("\n2. The author restores the test and adds a comment. Expect no blocking finding.");
            Files.writeString(test, "// Orders ship free from 50.\n" + original);
            command(repo, 0, Ctx.javaBinary(), "-jar", jar.toString(), "scan", "HEAD");
            System.out.println("\nDemo complete. In a trusted project, run doctor, then scan with the same base. Use check when ready to run project tests.");
            return 0;
        } catch (java.net.URISyntaxException e) {
            throw new IOException(e);
        } finally {
            if (!Fs.removeTree(tmp)) System.err.println("Could not remove the demo folder " + tmp);
        }
    }

    private static void command(Path repo, int expected, String... command) throws IOException {
        ProcessBuilder builder = new ProcessBuilder(command).directory(repo.toFile()).inheritIO();
        var env = builder.environment();
        env.keySet().removeIf(k -> k.toUpperCase(Locale.ROOT).startsWith("GIT_") || List.of("GITHUB_BASE_REF", "CHANGE_TARGET", "SDLC_BASE_BRANCH").contains(k));
        env.put("GIT_CONFIG_NOSYSTEM", "1");
        env.put("GIT_CONFIG_GLOBAL", repo.getParent().resolve("empty-config").toString());
        try {
            int code = builder.start().waitFor();
            if (code != expected) throw new IOException(command[0] + " exited " + code + ", expected " + expected);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Demo interrupted", e);
        }
    }
}
