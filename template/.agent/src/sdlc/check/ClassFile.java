package sdlc.check;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

// The head of a compiled class (JVMS chapter 4): its name, its superclass, whether it is abstract or an interface, the names of the methods it
// declares, and the file its SourceFile attribute names (null where it has none). The rest is walked to its end and not kept, so that a file cut
// short or one that goes on after its end is refused.
record ClassFile(String name, String superName, boolean isAbstract, boolean isInterface, java.util.Set<String> methods, String sourceFile) {
    static final long MAX_BYTES = 16L << 20;
    private static final int ACC_INTERFACE = 0x0200, ACC_ABSTRACT = 0x0400;

    static ClassFile read(Path file) throws IOException {
        java.nio.file.attribute.BasicFileAttributes at;
        try {
            at = Files.readAttributes(file, java.nio.file.attribute.BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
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
        }
    }

    private static ClassFile parse(ByteBuffer in) throws IOException {
        if (in.getInt() != 0xCAFEBABE) throw new IOException("it is not a class file");
        in.getShort();
        in.getShort();
        int count = u2(in);
        if (count == 0) throw new IOException("its constant pool is empty");
        int[] tags = new int[count], refs = new int[count];
        String[] texts = new String[count];
        for (int i = 1; i < count; i++) {
            int tag = in.get() & 0xFF;
            tags[i] = tag;
            switch (tag) {
                case 1 -> texts[i] = utf8(in);
                case 7 -> refs[i] = u2(in);
                case 8, 16, 19, 20 -> in.getShort();
                case 3, 4, 9, 10, 11, 12, 17, 18 -> in.getInt();
                case 15 -> skip(in, 3);
                case 5, 6 -> {
                    in.getLong();
                    i++;
                }
                default -> throw new IOException("it has a constant of unknown kind " + tag);
            }
        }
        int access = u2(in);
        String name = className(u2(in), tags, refs, texts);
        int sup = u2(in);
        String superName = sup == 0 ? null : className(sup, tags, refs, texts);
        skip(in, 2 * u2(in));
        members(in, null, tags, texts);
        java.util.TreeSet<String> methods = new java.util.TreeSet<>();
        members(in, methods, tags, texts);
        String source = classAttributes(in, tags, texts);
        if (in.hasRemaining()) throw new IOException("it goes on after its end");
        methods.remove("<init>");
        methods.remove("<clinit>");
        return new ClassFile(name, superName, (access & ACC_ABSTRACT) != 0, (access & ACC_INTERFACE) != 0, java.util.Collections.unmodifiableSortedSet(methods), source);
    }

    private static void members(ByteBuffer in, java.util.Set<String> names, int[] tags, String[] texts) throws IOException {
        int n = u2(in);
        for (int i = 0; i < n; i++) {
            in.getShort();
            int name = u2(in);
            in.getShort();
            if (names != null) names.add(text(name, tags, texts));
            attributes(in);
        }
    }

    private static String text(int index, int[] tags, String[] texts) throws IOException {
        if (index <= 0 || index >= tags.length || tags[index] != 1) throw new IOException("it names a method by a constant that is not a text");
        return texts[index];
    }

    private static void attributes(ByteBuffer in) throws IOException {
        int n = u2(in);
        for (int a = 0; a < n; a++) {
            in.getShort();
            long length = in.getInt() & 0xFFFFFFFFL;
            if (length > in.remaining()) throw new IOException("it ends early");
            skip(in, (int) length);
        }
    }

    // The attributes of the class: the text its SourceFile attribute names, or null.
    private static String classAttributes(ByteBuffer in, int[] tags, String[] texts) throws IOException {
        String source = null;
        int n = u2(in);
        for (int a = 0; a < n; a++) {
            int name = u2(in);
            long length = in.getInt() & 0xFFFFFFFFL;
            if (length > in.remaining()) throw new IOException("it ends early");
            boolean sourceFile = name > 0 && name < tags.length && tags[name] == 1 && "SourceFile".equals(texts[name]) && length == 2;
            if (!sourceFile) {
                skip(in, (int) length);
                continue;
            }
            int at = u2(in);
            source = at > 0 && at < tags.length && tags[at] == 1 ? texts[at] : null;
        }
        return source;
    }

    private static String className(int index, int[] tags, int[] refs, String[] texts) throws IOException {
        if (index <= 0 || index >= tags.length || tags[index] != 7) throw new IOException("it names a class by a constant that is not a class");
        int at = refs[index];
        if (at <= 0 || at >= tags.length || tags[at] != 1) throw new IOException("it names a class by a constant that is not a text");
        return texts[at];
    }

    private static String utf8(ByteBuffer in) throws IOException {
        int length = u2(in);
        if (length > in.remaining()) throw new IOException("it ends early");
        byte[] modified = new byte[length + 2];
        modified[0] = (byte) (length >> 8);
        modified[1] = (byte) length;
        in.get(modified, 2, length);
        try {
            return new DataInputStream(new ByteArrayInputStream(modified)).readUTF();
        } catch (java.io.UTFDataFormatException | java.io.EOFException e) {
            throw new IOException("it holds a text that is not modified UTF-8");
        }
    }

    private static int u2(ByteBuffer in) {
        return in.getShort() & 0xFFFF;
    }

    private static void skip(ByteBuffer in, int n) {
        in.position(in.position() + n);
    }
}
