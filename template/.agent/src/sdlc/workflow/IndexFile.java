package sdlc.workflow;

import java.security.MessageDigest;
import java.util.Arrays;

// A git index of version 2 as the fingerprint writes it: a header, the entries, any extensions, and the SHA-1 of all that.
final class IndexFile {
    private IndexFile() {}

    // Whether the bytes are such an index, whole, with its checksum.
    static boolean valid(byte[] b) {
        return walk(b, Long.MAX_VALUE) && Arrays.equals(b, b.length - 20, b.length, sha1(b), 0, 20);
    }

    // Sets the ctime of every entry whose ctime or mtime is at or after start (seconds) to zero, so git reads that file again;
    // the checksum is written anew. False if the bytes are no index of version 2.
    static boolean spoil(byte[] b, long start) {
        if (!walk(b, start)) return false;
        System.arraycopy(sha1(b), 0, b, b.length - 20, 20);
        return true;
    }

    // The index with only the entries whose names the test keeps, and no extension; null if the bytes are no valid index.
    static byte[] prune(byte[] b, java.util.function.Predicate<byte[]> keep) {
        if (!valid(b)) return null;
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        out.write(b, 0, 12);
        long n = u32(b, 8);
        long kept = 0;
        int at = 12;
        for (long i = 0; i < n; i++) {
            int nameEnd = nameEnd(b, at, b.length - 20);
            int next = at + ((nameEnd - at + 8) & ~7);
            if (keep.test(Arrays.copyOfRange(b, at + 62, nameEnd))) {
                out.write(b, at, next - at);
                kept++;
            }
            at = next;
        }
        out.write(new byte[20], 0, 20);
        byte[] pruned = out.toByteArray();
        for (int k = 0; k < 4; k++) pruned[8 + k] = (byte) (kept >>> (24 - 8 * k));
        System.arraycopy(sha1(pruned), 0, pruned, pruned.length - 20, 20);
        return pruned;
    }

    private static int nameEnd(byte[] b, int at, int end) {
        int len = ((b[at + 60] & 0xff) << 8 | b[at + 61] & 0xff) & 0xfff;
        if (len < 0xfff) return at + 62 + len;
        int nameEnd = at + 62;
        while (nameEnd < end && b[nameEnd] != 0) nameEnd++;
        return nameEnd;
    }

    private static boolean walk(byte[] b, long start) {
        if (b.length < 32 || b[0] != 'D' || b[1] != 'I' || b[2] != 'R' || b[3] != 'C' || u32(b, 4) != 2) return false;
        long n = u32(b, 8);
        int end = b.length - 20;
        int at = 12;
        for (long i = 0; i < n; i++) {
            if (at + 62 > end) return false;
            int flags = (b[at + 60] & 0xff) << 8 | b[at + 61] & 0xff;
            if ((flags & 0x4000) != 0) return false;
            int nameEnd = nameEnd(b, at, end);
            if (nameEnd >= end) return false;
            if (u32(b, at) >= start || u32(b, at + 8) >= start) Arrays.fill(b, at, at + 8, (byte) 0);
            at += (nameEnd - at + 8) & ~7;
        }
        return at <= end;
    }

    private static long u32(byte[] b, int at) {
        return (b[at] & 0xffL) << 24 | (b[at + 1] & 0xffL) << 16 | (b[at + 2] & 0xffL) << 8 | b[at + 3] & 0xffL;
    }

    private static byte[] sha1(byte[] b) {
        try {
            MessageDigest d = MessageDigest.getInstance("SHA-1");
            d.update(b, 0, b.length - 20);
            return d.digest();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
