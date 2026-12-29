package net.skynes.neronos.runtime;

import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.HexFormat;

/** Never extract archives or use a caller-supplied path, size, digest or boot parameter. */
final class RuntimeInputs {
    static final long KERNEL = 48386560L;
    static final long BOOT_SIZE = 50484612L;
    static final String BOOT = "d225ba4989ede4980505312ee640cb4a2b99116f4ec4ec9784a711ebeb3b1715";
    static final long STACK_SIZE = 280094720L;
    static final String STACK = "f54f49c9a1107a8e9563b26eebe813356a893a83143908e09bf2587d97d9e23a";

    static final String TEMPLATE = "efb69792988c2b2345a15fcef2130fd7e446f3539a4aa4e29496cf54d2268777";
    static final long TEMPLATE_SIZE = 505456908L;
    static final long MEDIA_LIMIT = 512L << 20;
    private static final String KERNEL_HASH = "c6ea940df0acfbf2c4e4ede01b1e5ce7c7a586cf8132f730773fc20e1c88d0f3";

    static void clearMedia(Path root) throws IOException {
        if (Files.notExists(root, LinkOption.NOFOLLOW_LINKS)) return;
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) throw new IOException("invalid staging directory");
        try (var files = Files.newDirectoryStream(root)) {
            for (Path entry : files) {
                String name = entry.getFileName().toString();
                if (!(name.equals("kernel") || name.equals("initrd")) || !Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS))
                    throw new IOException("unexpected staging entry");
            }
        }
        Files.deleteIfExists(root.resolve("initrd"));
        Files.deleteIfExists(root.resolve("kernel"));
        Files.delete(root);
    }

    // Private on-disk snapshot, not the generic 320 MiB RAM handoff. No extraction.
    static void stage(Path file, InputStream input, long limit, String digest,
                      java.util.function.BooleanSupplier valid) throws Exception {
        byte[] buf = new byte[65536];
        long count = 0;
        try (var out = Files.newOutputStream(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            for (;;) {
                if (!valid.getAsBoolean()) throw new SecurityException("revoked");
                int n = input.read(buf,0,(int)Math.min(buf.length,limit-count+1));
                if (n == -1) break;
                if (n == 0 || (count += n) > limit) throw new IOException("media size");
                out.write(buf,0,n);
            }
        }
        if (count == 0 || !file.toFile().setReadOnly()) throw new IOException("snapshot");
        var sha = MessageDigest.getInstance("SHA-256");
        try (var in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            int n;
            while ((n=in.read(buf)) != -1) {
                if (!valid.getAsBoolean() || (count -= n) < 0) throw new SecurityException("media snapshot");
                sha.update(buf,0,n);
            }
        }
        if (count != 0 || !valid.getAsBoolean() || !HexFormat.of().formatHex(sha.digest()).equals(digest))
            throw new SecurityException("media digest");
    }

    // Only broker.pub can vary: 64 bytes just before the final 124-byte newc trailer.
    // Hash the original while reading and the personalized bytes again from disk.
    static byte[] personalize(InputStream image, OutputStream out, String publicHex,
                              java.util.function.BooleanSupplier valid) throws Exception {
        if (!publicHex.matches("[0-9a-f]{64}")) throw new SecurityException("broker identity");
        var original = MessageDigest.getInstance("SHA-256");
        var local = MessageDigest.getInstance("SHA-256");
        byte[] buf = new byte[65536];
        long remaining = TEMPLATE_SIZE - 188;
        while (remaining > 0) {
            if (!valid.getAsBoolean()) throw new SecurityException("revoked");
            int n = image.read(buf,0,(int)Math.min(remaining,buf.length));
            if (n <= 0) throw new EOFException();
            original.update(buf,0,n);
            local.update(buf,0,n);
            out.write(buf,0,n);
            remaining -= n;
        }
        byte[] tail = image.readNBytes(188);
        original.update(tail);
        if (tail.length != 188 || image.read() != -1 || !valid.getAsBoolean()
                || !HexFormat.of().formatHex(original.digest()).equals(TEMPLATE))
            throw new SecurityException("unreviewed template");
        System.arraycopy(publicHex.getBytes(java.nio.charset.StandardCharsets.US_ASCII),0,tail,0,64);
        local.update(tail);
        out.write(tail);
        return local.digest();
    }

    static void stageMedia(Path root, InputStream kernel, InputStream image, MediaChannel session,
                           String publicHex) throws Exception {
        if (!TEMPLATE.equals(session.guestDigest())) throw new SecurityException("unapproved guest");
        if (root.toFile().getUsableSpace() < KERNEL + MEDIA_LIMIT + (1L << 30)) throw new IOException("space");
        stage(root.resolve("kernel"),kernel,KERNEL,KERNEL_HASH,session::valid);
        Path file = root.resolve("initrd");
        byte[] expected;
        try (var out = Files.newOutputStream(file,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE)) {
            expected = personalize(image,out,publicHex,session::valid);
        }
        if (!file.toFile().setReadOnly() || Files.size(file)!=TEMPLATE_SIZE) throw new IOException("snapshot");
        var sha = MessageDigest.getInstance("SHA-256");
        try (var in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n=in.read(buf))!=-1) {
                if (!session.valid()) throw new SecurityException("revoked");
                sha.update(buf,0,n);
            }
        }
        if (!session.valid() || !MessageDigest.isEqual(expected,sha.digest())) throw new SecurityException("media digest");
    }

    static void copy(InputStream in, Path directory, boolean boot) throws Exception {
        var hash = MessageDigest.getInstance("SHA-256");
        byte[] chunk = new byte[65536];
        String[] names = boot ? new String[]{"kernel", "initrd"} : new String[]{"stack.tar"};
        for (String name : names) {
            long left = boot ? (name.equals("kernel") ? KERNEL : BOOT_SIZE - KERNEL) : STACK_SIZE;
            if (left <= 0) throw new IOException("invalid image size");
            Path target = directory.resolve(name);
            try (var out = Files.newOutputStream(target, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                while (left > 0) {
                    int n = in.read(chunk, 0, (int)Math.min(left, chunk.length));
                    if (n <= 0) throw new EOFException();
                    out.write(chunk, 0, n);
                    left -= n;
                }
            }
            if (!target.toFile().setReadOnly()) throw new IOException("read-only");
        }
        if (in.read() != -1) throw new SecurityException("trailing data");
        for (String name : names) {
            try (var stored = Files.newInputStream(directory.resolve(name), LinkOption.NOFOLLOW_LINKS)) {
                int n;
                while ((n = stored.read(chunk)) != -1) hash.update(chunk, 0, n);
            }
        }
        if (!HexFormat.of().formatHex(hash.digest()).equals(boot ? BOOT : STACK)) {
            throw new SecurityException("digest");
        }
    }
}
