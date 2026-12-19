package de.checkip;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/**
 * /checkip import: liest die vorhandenen Server-Logs (logs/latest.log und logs/*.log.gz) und übernimmt daraus
 * die früheren Logins samt IP. So ist die Historie schon da, bevor das Plugin installiert wurde -
 * soweit die Logs noch aufbewahrt werden. Mehrfaches Ausführen ist unproblematisch.
 */
final class LogImporter {
    private static final Pattern LOGIN = Pattern.compile(
            "([\\w.\\-*]{1,32})\\[/([0-9a-fA-F:.%]+):\\d+\\] logged in with entity id");
    private static final Pattern UUID_LINE = Pattern.compile(
            "UUID of player ([\\w.\\-*]{1,32}) is ([0-9a-fA-F\\-]{36})");
    private static final Pattern TIME = Pattern.compile("^\\[(\\d{2}):(\\d{2}):(\\d{2})");
    private static final Pattern FILE_DATE = Pattern.compile("^(\\d{4})-(\\d{2})-(\\d{2})-\\d+\\.log(?:\\.gz)?$");

    /** Pro (Name, IP) nur frühester und spätester Login - das hält den Speicherbedarf klein. */
    private static final class Agg {
        final String name;
        final String ip;
        long first = Long.MAX_VALUE;
        long last = 0L;

        Agg(String name, String ip) {
            this.name = name;
            this.ip = ip;
        }
    }

    private record Scan(Map<String, Agg> logins, Map<String, UUID> uuids, int files) {
    }

    private final CheckIpPlugin plugin;
    private final AtomicBoolean running = new AtomicBoolean(false);

    LogImporter(CheckIpPlugin plugin) {
        this.plugin = plugin;
    }

    void start(CommandSender sender) {
        Msg msg = plugin.msg();
        if (!running.compareAndSet(false, true)) {
            msg.send(sender, "import-running");
            return;
        }
        File root = plugin.getDataFolder().getAbsoluteFile().getParentFile().getParentFile();
        File logs = new File(root, "logs");
        if (!logs.isDirectory()) {
            running.set(false);
            msg.send(sender, "import-nologs");
            return;
        }
        msg.send(sender, "import-start");
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            Scan scan = null;
            try {
                scan = scan(logs);
            } catch (RuntimeException ex) {
                plugin.getLogger().severe("Log-Import fehlgeschlagen: " + ex);
            }
            Scan result = scan;
            if (!plugin.isEnabled()) {
                running.set(false);
                return;
            }
            Bukkit.getScheduler().runTask(plugin, () -> {
                try {
                    if (result == null) {
                        msg.send(sender, "import-failed");
                    } else {
                        apply(sender, result);
                    }
                } finally {
                    running.set(false);
                }
            });
        });
    }

    private Scan scan(File logs) {
        File[] files = logs.listFiles((dir, name) -> FILE_DATE.matcher(name).matches() || name.equals("latest.log"));
        if (files == null) {
            files = new File[0];
        }
        Arrays.sort(files, Comparator.comparing(File::getName));
        ZoneId zone = ZoneId.systemDefault();
        Map<String, Agg> logins = new HashMap<>();
        Map<String, UUID> uuids = new HashMap<>();
        int read = 0;

        for (File f : files) {
            LocalDate date;
            Matcher dm = FILE_DATE.matcher(f.getName());
            try {
                date = dm.matches()
                        ? LocalDate.of(Integer.parseInt(dm.group(1)), Integer.parseInt(dm.group(2)), Integer.parseInt(dm.group(3)))
                        : Instant.ofEpochMilli(f.lastModified()).atZone(zone).toLocalDate();
            } catch (DateTimeException ex) {
                continue;
            }
            try (BufferedReader reader = open(f)) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.indexOf("logged in with entity id") < 0 && line.indexOf("UUID of player") < 0) {
                        continue;
                    }
                    Matcher um = UUID_LINE.matcher(line);
                    if (um.find()) {
                        try {
                            uuids.put(um.group(1).toLowerCase(Locale.ROOT), UUID.fromString(um.group(2)));
                        } catch (IllegalArgumentException ignored) {
                            // kaputte UUID in der Zeile
                        }
                        continue;
                    }
                    Matcher lm = LOGIN.matcher(line);
                    Matcher tm = TIME.matcher(line);
                    if (!lm.find() || !tm.find()) {
                        continue;
                    }
                    long time;
                    try {
                        time = LocalDateTime.of(date, LocalTime.of(Integer.parseInt(tm.group(1)),
                                Integer.parseInt(tm.group(2)), Integer.parseInt(tm.group(3))))
                                .atZone(zone).toInstant().toEpochMilli();
                    } catch (DateTimeException ex) {
                        continue;
                    }
                    String ip = IpStore.normalize(lm.group(2));
                    if (ip == null) {
                        continue;
                    }
                    Agg agg = logins.computeIfAbsent(lm.group(1).toLowerCase(Locale.ROOT) + "\t" + ip,
                            k -> new Agg(lm.group(1), ip));
                    agg.first = Math.min(agg.first, time);
                    agg.last = Math.max(agg.last, time);
                }
                read++;
            } catch (IOException ex) {
                plugin.getLogger().warning("Log-Datei konnte nicht gelesen werden: " + f.getName() + " (" + ex.getMessage() + ")");
            }
        }
        return new Scan(logins, uuids, read);
    }

    private static BufferedReader open(File f) throws IOException {
        FileInputStream in = new FileInputStream(f);
        try {
            if (f.getName().endsWith(".gz")) {
                return new BufferedReader(new InputStreamReader(new GZIPInputStream(in), StandardCharsets.UTF_8));
            }
            return new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        } catch (IOException ex) {
            in.close();
            throw ex;
        }
    }

    /** Läuft im Main-Thread, weil der IpStore nur dort angefasst wird. */
    private void apply(CommandSender sender, Scan scan) {
        IpStore store = plugin.store();
        int imported = 0;
        int skipped = 0;
        for (Agg agg : scan.logins().values()) {
            UUID id = scan.uuids().get(agg.name.toLowerCase(Locale.ROOT));
            if (id == null) {
                id = store.findByName(agg.name);
            }
            if (id == null) {
                OfflinePlayer off = Bukkit.getOfflinePlayerIfCached(agg.name);
                if (off != null) {
                    id = off.getUniqueId();
                }
            }
            if (id == null) {
                skipped++;
                continue;
            }
            store.record(id, agg.name, agg.ip, agg.first);
            store.record(id, agg.name, agg.ip, agg.last);
            imported++;
        }
        store.saveAsync();
        plugin.msg().send(sender, "import-done", "%logins%", imported, "%files%", scan.files(), "%skipped%", skipped);
    }
}
