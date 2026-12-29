package net.skynes.neronos.voice;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** The APK contains a pinned archive. Publish a directory only after extraction is complete. */
final class ModelFiles {
    static final String NAME = "vosk-model-small-ru-0.22";
    interface Source { InputStream open() throws IOException; }

    private ModelFiles() {}

    static synchronized Path ensure(Path root, Source source, BooleanSupplier active) throws IOException {
        Path target = root.resolve(NAME);
        Path staging = root.resolve(NAME + ".partial");
        if (Files.isDirectory(target)) return target;
        clear(staging);
        Files.createDirectories(staging);
        try {
            try (ZipInputStream zip = new ZipInputStream(source.open())) {
                byte[] buffer = new byte[64 * 1024];
                for (ZipEntry item; (item = zip.getNextEntry()) != null;) {
                    String name = item.getName();
                    if (!name.startsWith(NAME + "/")) throw new IOException("Unexpected model root");
                    Path path = staging.resolve(name.substring(NAME.length() + 1)).normalize();
                    if (!path.startsWith(staging)) throw new IOException("Invalid model path");
                    if (item.isDirectory()) {
                        Files.createDirectories(path);
                        continue;
                    }
                    Files.createDirectories(path.getParent());
                    try (var out = Files.newOutputStream(path)) {
                        for (int n; (n = zip.read(buffer)) != -1;) {
                            if (!active.getAsBoolean()) throw new CancellationException();
                            out.write(buffer, 0, n);
                        }
                    }
                }
            }
            for (String file : new String[]{"am/final.mdl", "conf/model.conf", "graph/Gr.fst", "graph/HCLr.fst"}) {
                if (Files.size(staging.resolve(file)) == 0) throw new IOException("Empty model file");
            }
            if (!active.getAsBoolean()) throw new CancellationException();
            return Files.move(staging, target, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            clear(staging);
        }
    }

    private static void clear(Path staging) throws IOException {
        if (!Files.exists(staging)) return;
        try (Stream<Path> files = Files.walk(staging)) {
            for (Path path : files.sorted(Comparator.reverseOrder()).toArray(Path[]::new)) {
                Files.delete(path);
            }
        }
    }
}
