package de.checkip;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Hängt Log-Zeilen an Tagesdateien an (plugins/CheckIP/logs/&lt;art&gt;/yyyy-MM-dd.tsv).
 * Zeilen werden in eine Warteschlange gelegt und gesammelt im Hintergrund geschrieben.
 * Aufbewahrung: alte Tagesdateien werden einfach gelöscht.
 * Zeilenformat (tab-getrennt): Zeitstempel, UUID, ...
 */
final class LogWriter {
    enum Kind {
        MONEY("money"), COMMANDS("commands"), AUDIT("audit");

        final String dir;

        Kind(String dir) {
            this.dir = dir;
        }
    }

    private record Pending(Kind kind, long time, String line) {
    }

    private final CheckIpPlugin plugin;
    private final File root;
    private final Queue<Pending> queue = new ConcurrentLinkedQueue<>();

    LogWriter(CheckIpPlugin plugin) {
        this.plugin = plugin;
        this.root = new File(plugin.getDataFolder(), "logs");
    }

    File root() {
        return root;
    }

    private static String clean(Object o) {
        return String.valueOf(o).replace('\t', ' ').replace('\n', ' ').replace('\r', ' ');
    }

    /** Fügt eine Zeile hinzu: time \t fields[0] (UUID) \t fields[1] ... */
    void add(Kind kind, long time, Object... fields) {
        StringBuilder sb = new StringBuilder().append(time);
        for (Object f : fields) {
            sb.append('\t').append(clean(f));
        }
        queue.add(new Pending(kind, time, sb.toString()));
    }

    File dayFile(Kind kind, long time) {
        LocalDate day = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).toLocalDate();
        return new File(new File(root, kind.dir), day + ".tsv");
    }

    /** Schreibt alle wartenden Zeilen (thread-sicher, darf asynchron laufen). */
    synchronized void flush() {
        if (queue.isEmpty()) {
            return;
        }
        Map<File, StringBuilder> byFile = new HashMap<>();
        Pending p;
        while ((p = queue.poll()) != null) {
            byFile.computeIfAbsent(dayFile(p.kind(), p.time()), k -> new StringBuilder()).append(p.line()).append('\n');
        }
        for (Map.Entry<File, StringBuilder> e : byFile.entrySet()) {
            try {
                Files.createDirectories(e.getKey().getParentFile().toPath());
                Files.writeString(e.getKey().toPath(), e.getValue(), StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            } catch (IOException ex) {
                plugin.getLogger().severe("Log konnte nicht geschrieben werden (" + e.getKey().getName() + "): " + ex.getMessage());
            }
        }
    }

    /** Löscht Tagesdateien, die älter als days Tage sind. */
    void purge(Kind kind, int days) {
        File[] files = new File(root, kind.dir).listFiles();
        if (files == null || days <= 0) {
            return;
        }
        LocalDate cutoff = LocalDate.now().minusDays(days);
        for (File f : files) {
            String name = f.getName();
            if (!name.endsWith(".tsv") || name.length() < 14) {
                continue;
            }
            try {
                if (LocalDate.parse(name.substring(0, 10)).isBefore(cutoff) && !f.delete()) {
                    plugin.getLogger().warning("Altes Log konnte nicht gelöscht werden: " + name);
                }
            } catch (DateTimeParseException ignored) {
                // fremde Datei, ignorieren
            }
        }
    }
}
