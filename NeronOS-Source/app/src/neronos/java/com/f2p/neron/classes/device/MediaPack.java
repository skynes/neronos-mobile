package com.f2p.neron.classes.device;

import android.content.Context;
import android.os.ParcelFileDescriptor;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.HexFormat;

/** Untrusted transport: kernel || unenrolled initramfs. Never unpack or execute received bytes. */
final class MediaPack {
    enum Part {
        KERNEL("media-v1.kernel", 48386560L, "c6ea940df0acfbf2c4e4ede01b1e5ce7c7a586cf8132f730773fc20e1c88d0f3"),
        IMAGE("media-v1.cpio", 505456908L, "efb69792988c2b2345a15fcef2130fd7e446f3539a4aa4e29496cf54d2268777");
        final String name, sha;
        final long size;
        Part(String name, long size, String sha) { this.name = name; this.size = size; this.sha = sha; }
    }
    static final long SIZE = Part.KERNEL.size + Part.IMAGE.size;
    // A new template has a separate publication slot. A failed transfer never
    // replaces a previous revision, and an old slot never satisfies installed().
    static final String SLOT = "media-v1-" + Part.IMAGE.sha;
    private static final int READ = OsConstants.O_RDONLY | OsConstants.O_CLOEXEC
            | OsConstants.O_NOFOLLOW | OsConstants.O_NONBLOCK;
    private final File root, stage, pack;

    MediaPack(Context app) {
        root = app.getNoBackupFilesDir();
        stage = new File(root, "." + SLOT + ".partial");
        pack = new File(root, SLOT);
    }

    private static boolean owned(StructStat s, int mode) {
        return s.st_uid == android.os.Process.myUid() && (s.st_mode & 07777) == mode;
    }
    private static void check(boolean ok) throws IOException {
        if (!ok) throw new IOException("media pack rejected");
    }
    private static void directory(File dir) throws Exception {
        var s = Os.lstat(dir.getPath());
        check(OsConstants.S_ISDIR(s.st_mode) && owned(s, 0700));
    }
    private static void validate(StructStat s, Part part) throws Exception {
        check(OsConstants.S_ISREG(s.st_mode) && s.st_nlink == 1 && owned(s, 0400) && s.st_size == part.size);
    }
    private static void syncDir(File dir) throws Exception {
        FileDescriptor fd = Os.open(dir.getPath(), READ, 0);
        try { check(OsConstants.S_ISDIR(Os.fstat(fd).st_mode)); Os.fsync(fd); } finally { Os.close(fd); }
    }
    private static ParcelFileDescriptor open(File dir, Part part) throws Exception {
        directory(dir);
        var fd = Os.open(new File(dir, part.name).getPath(), READ, 0);
        try {
            validate(Os.fstat(fd), part);
            return ParcelFileDescriptor.dup(fd);
        } finally { Os.close(fd); }
    }
    ParcelFileDescriptor open(Part part) throws Exception { return open(pack, part); }

    boolean installed() {
        try {
            directory(pack);
            for (Part part : Part.values()) validate(Os.lstat(new File(pack, part.name).getPath()), part);
            return true;
        } catch (Exception missing) { return false; }
    }

    private static void transfer(InputStream source, FileOutputStream target, Part part, byte[] buffer) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        for (long left = part.size; left > 0;) {
            int n = source.read(buffer, 0, (int)Math.min(buffer.length, left));
            check(n > 0);
            digest.update(buffer, 0, n);
            if (target != null) target.write(buffer, 0, n);
            left -= n;
        }
        check(HexFormat.of().formatHex(digest.digest()).equals(part.sha));
    }

    private void cleanStage() throws Exception {
        if (!Files.exists(stage.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) return;
        directory(stage);
        // Only these two private scratch names are ours. Never recurse or follow links.
        for (Part part : Part.values()) Files.deleteIfExists(new File(stage, part.name).toPath());
        Files.delete(stage.toPath());
    }

    // Caller serializes imports. An interrupted copy is never visible through open() or installed().
    private void copy(InputStream source) throws Exception {
        cleanStage();
        check(root.getUsableSpace() >= SIZE + (1L << 30));
        Os.mkdir(stage.getPath(), 0700);
        try {
            directory(stage);
            byte[] buffer = new byte[256 * 1024];
            for (Part part : Part.values()) {
                File file = new File(stage, part.name);
                Files.createFile(file.toPath());
                try (var out = new FileOutputStream(file)) {
                    transfer(source, out, part, buffer);
                    Os.fchmod(out.getFD(), 0400);
                    out.getFD().sync();
                }
            }
            check(source.read() == -1);
            for (Part part : Part.values()) {
                try (var input = new ParcelFileDescriptor.AutoCloseInputStream(open(stage, part))) {
                    transfer(input, null, part, buffer);
                    check(input.read() == -1);
                }
            }
            syncDir(stage);
            Os.rename(stage.getPath(), pack.getPath());
            syncDir(root);
        } finally { cleanStage(); }
    }

    void install(Context app) throws Exception {
        File source = MediaInbox.path(app);
        check(!Files.exists(pack.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS));
        var fd = Os.open(source.getPath(), READ, 0);
        try {
            var s = Os.fstat(fd);
            check(OsConstants.S_ISREG(s.st_mode) && s.st_size == SIZE && s.st_nlink == 1
                    && s.st_uid == android.os.Process.myUid());
            try (var input = new ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(fd))) {
                copy(input);
            }
            check(installed());
            // Never remove a replacement, a failed input, or anything outside the fixed inbox.
            var now = Os.lstat(source.getPath());
            if (s.st_dev == now.st_dev && s.st_ino == now.st_ino) Files.delete(source.toPath());
        } finally { Os.close(fd); }
    }
}
