package sdlc.util;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

public final class Digests {
    private Digests() {}

    private static MessageDigest digest(String algorithm) {
        try {
            return MessageDigest.getInstance(algorithm);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // Git hashes the object header and the bytes. The id on the tree tells us the repository format.
    public static String blobId(byte[] bytes, int length, int digits) {
        MessageDigest md = digest(digits == 64 ? "SHA-256" : "SHA-1");
        md.update(("blob " + length + "\0").getBytes(StandardCharsets.US_ASCII));
        md.update(bytes, 0, length);
        return HexFormat.of().formatHex(md.digest());
    }

    public static MessageDigest sha256() {
        return digest("SHA-256");
    }

    public static String sha256(String text) {
        return HexFormat.of().formatHex(sha256().digest(text.getBytes(StandardCharsets.UTF_8)));
    }
}
