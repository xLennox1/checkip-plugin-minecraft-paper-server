package de.checkip;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/** Liest die neuesten Einträge eines Spielers aus den Tagesdateien (neueste zuerst). Darf asynchron laufen. */
final class LogReader {
    private LogReader() {
    }

    static List<String[]> read(File root, LogWriter.Kind kind, UUID uuid, int max) {
        File[] files = new File(root, kind.dir).listFiles((dir, name) -> name.endsWith(".tsv"));
        List<String[]> out = new ArrayList<>();
        if (files == null) {
            return out;
        }
        Arrays.sort(files, Comparator.comparing(File::getName).reversed());
        String id = uuid.toString();
        for (File f : files) {
            if (out.size() >= max) {
                break;
            }
            String content;
            try {
                content = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            } catch (IOException ex) {
                continue;
            }
            String[] lines = content.split("\n", -1);
            for (int i = lines.length - 1; i >= 0 && out.size() < max; i--) {
                String line = lines[i];
                if (line.indexOf(id) < 0) {
                    continue;
                }
                String[] parts = line.split("\t", -1);
                if (parts.length > 2 && parts[1].equals(id)) {
                    out.add(parts);
                }
            }
        }
        return out;
    }
}
