package sdlc.check;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Collections;
import java.util.Set;
import java.util.TreeSet;

// The head of a compiled class (JVMS chapter 4): its name, its superclass, whether it is abstract or an interface, the names of the methods it
// declares, and the file its SourceFile attribute names (null where it has none). The rest is walked to its end and not kept, so that a file cut
// short or one that goes on after its end is refused.
record ClassFile(String name, String superName, boolean isAbstract, boolean isInterface, Set<String> methods, String sourceFile) {
    static final long MAX_BYTES = 16L << 20;
    private static final int ACC_INTERFACE = 0x0200, ACC_ABSTRACT = 0x0400;

    static ClassFile read(Path file) throws IOException {
        BasicFileAttributes at;
        try {
            at = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (IOException e) {
            throw new IOException("it cannot be opened");
        }
        if (!at.isRegularFile()) throw new IOException("it is not a plain file");
        if (at.size() > MAX_BYTES) throw new IOException("it is larger than " + (MAX_BYTES >> 20) + " MB");
        byte[] bytes;
        try {
            bytes = Files.readAllBytes(file);
        } catch (IOException e) {
            throw new IOException("it cannot be opened");
        }
        return read(bytes);
    }

    static ClassFile read(byte[] bytes) throws IOException {
        if (bytes.length > MAX_BYTES) throw new IOException("it is larger than " + (MAX_BYTES >> 20) + " MB");
        try {
            return parse(ByteBuffer.wrap(bytes));
        } catch (BufferUnderflowException | IndexOutOfBoundsException | IllegalArgumentException e) {
            throw new IOException("it ends early");
        } catch (java.io.UTFDataFormatException e) {
            throw new IOException("it holds a text that is not modified UTF-8");
        }
    }

    private static ClassFile parse(ByteBuffer in) throws IOException {
        if (in.getInt() != 0xCAFEBABE) throw new IOException("it is not a class file");
        in.getInt(); // minor and major versions
        int count = in.getChar(); // unsigned, big-endian u2
        if (count == 0) throw new IOException("its constant pool is empty");
        Pool pool = new Pool(in, new int[count], new String[count]);
        for (int i = 1; i < count; i++) {
            pool.offsets[i] = in.position();
            int tag = Byte.toUnsignedInt(in.get());
            switch (tag) {
                case 1 -> pool.utf8(i);
                case 7, 8, 16, 19, 20 -> in.getShort();
                case 3, 4, 9, 10, 11, 12, 17, 18 -> in.getInt();
                case 15 -> in.position(in.position() + 3);
                case 5, 6 -> {
                    in.getLong();
                    i++;
                }
                default -> throw new IOException("it has a constant of unknown kind " + tag);
            }
        }
        int access = in.getChar();
        String name = pool.className(in.getChar());
        int sup = in.getChar();
        String superName = sup == 0 ? null : pool.className(sup);
        int interfaces = in.getChar();
        in.position(in.position() + 2 * interfaces);
        pool.members(null);
        var methods = new TreeSet<String>();
        pool.members(methods);
        String source = pool.attributes(true);
        if (in.hasRemaining()) throw new IOException("it goes on after its end");
        return new ClassFile(name, superName, (access & ACC_ABSTRACT) != 0, (access & ACC_INTERFACE) != 0, Collections.unmodifiableSortedSet(methods), source);
    }

    // Index the pool in place. Unused slots (including the second half of a long or double) have no offset.
    private record Pool(ByteBuffer in, int[] offsets, String[] texts) {
        // ASCII needs no decoding until referenced. Validate every other constant with the JDK's modified UTF-8 reader, even if unused.
        void utf8(int index) throws IOException {
            int n = in.getChar(), start = in.position();
            in.position(start + n);
            byte[] bytes = in.array();
            for (int i = start; i < start + n; i++) {
                if (bytes[i] >= 0) continue;
                texts[index] = new DataInputStream(new ByteArrayInputStream(bytes, start - 2, n + 2)).readUTF();
                break;
            }
        }

        boolean has(int i, int tag) {
            return i < offsets.length && offsets[i] != 0 && in.get(offsets[i]) == tag;
        }

        String text(int i) {
            if (!has(i, 1)) return null;
            int at = offsets[i] + 1;
            if (texts[i] == null) texts[i] = new String(in.array(), at + 2, in.getChar(at), StandardCharsets.US_ASCII);
            return texts[i];
        }

        String className(int i) throws IOException {
            if (!has(i, 7)) throw new IOException("it names a class by a constant that is not a class");
            String name = text(in.getChar(offsets[i] + 1));
            if (name == null) throw new IOException("it names a class by a constant that is not a text");
            return name;
        }

        void members(Set<String> methods) throws IOException {
            for (int n = in.getChar(); n > 0; n--) {
                in.getShort(); // flags
                int name = in.getChar();
                in.getShort(); // descriptor
                if (methods != null) {
                    String method = text(name);
                    if (method == null) throw new IOException("it names a method by a constant that is not a text");
                    if (!method.equals("<init>") && !method.equals("<clinit>")) methods.add(method);
                }
                attributes(false);
            }
        }

        String attributes(boolean ofClass) throws IOException {
            String source = null;
            for (int n = in.getChar(); n > 0; n--) {
                int name = in.getChar(), length = in.getInt();
                if (length < 0 || length > in.remaining()) throw new IOException("it ends early");
                if (ofClass && length == 2 && "SourceFile".equals(text(name))) source = text(in.getChar());
                else in.position(in.position() + length);
            }
            return source;
        }
    }
}
