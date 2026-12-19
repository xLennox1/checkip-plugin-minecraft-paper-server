package de.checkip;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.logging.Logger;

final class FileUtil {
    private static final Object LOCK = new Object();

    private FileUtil() {
    }

    /** Schreibt atomar (tmp-Datei + Move), damit nie eine halbe Datei entsteht. Thread-sicher. */
    static void writeAtomic(File file, String data, Logger log) {
        synchronized (LOCK) {
            try {
                File parent = file.getParentFile();
                if (parent != null) {
                    Files.createDirectories(parent.toPath());
                }
                File tmp = new File(file.getPath() + ".tmp");
                Files.writeString(tmp.toPath(), data, StandardCharsets.UTF_8);
                try {
                    Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException ex) {
                    Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
                }
            } catch (IOException ex) {
                log.severe(file.getName() + " konnte nicht gespeichert werden: " + ex.getMessage());
            }
        }
    }
}
