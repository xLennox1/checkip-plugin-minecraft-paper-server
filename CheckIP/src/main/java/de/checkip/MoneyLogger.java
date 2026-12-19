package de.checkip;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.plugin.RegisteredServiceProvider;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Protokolliert Kontostand-Änderungen über jedes Vault-Economy-Plugin (EssentialsX, CMI, XConomy, ...).
 * Vault selbst meldet keine Transaktionen, deshalb werden die Kontostände der Online-Spieler regelmäßig verglichen.
 * Wird bei Spielern A: -500 und B: +500 im selben Durchlauf erkannt, gilt das als Überweisung A -> B.
 * Änderungen, die passieren, während ein Spieler offline ist, werden beim nächsten Join erkannt.
 * Vault wird per Reflection angesprochen (keine feste Abhängigkeit).
 * Zeile: ts, uuid, name, alt, neu, befehl, gegenpartei, offline(0/1)
 */
final class MoneyLogger {
    private record Change(Player player, double oldBalance, double newBalance) {
        double delta() {
            return newBalance - oldBalance;
        }
    }

    private final CheckIpPlugin plugin;
    private final LogWriter writer;
    private final CommandLogger commands;
    private final File balanceFile;
    private final Map<UUID, Double> last = new HashMap<>();
    private final Map<UUID, Double> persisted = new HashMap<>();
    private Object economy;
    private Method getBalance;
    private boolean dirty;

    MoneyLogger(CheckIpPlugin plugin, LogWriter writer, CommandLogger commands) {
        this.plugin = plugin;
        this.writer = writer;
        this.commands = commands;
        this.balanceFile = new File(plugin.getDataFolder(), "balances.tsv");
        loadBalances();
    }

    boolean enabled() {
        return plugin.getConfig().getBoolean("logs.money.enabled", true);
    }

    boolean available() {
        return resolveEconomy();
    }

    private boolean resolveEconomy() {
        if (economy != null) {
            return true;
        }
        try {
            Class<?> econClass = Class.forName("net.milkbowl.vault.economy.Economy");
            RegisteredServiceProvider<?> rsp = Bukkit.getServicesManager().getRegistration(econClass);
            if (rsp == null) {
                return false;
            }
            economy = rsp.getProvider();
            getBalance = econClass.getMethod("getBalance", OfflinePlayer.class);
            plugin.getLogger().info("Money-Log: Economy gefunden (" + economy.getClass().getSimpleName() + ").");
            return true;
        } catch (ReflectiveOperationException | LinkageError ex) {
            return false;
        }
    }

    /** NaN, wenn kein Kontostand ermittelt werden kann. */
    double balance(OfflinePlayer p) {
        if (!resolveEconomy()) {
            return Double.NaN;
        }
        try {
            return ((Number) getBalance.invoke(economy, p)).doubleValue();
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return Double.NaN;
        }
    }

    // ------------------------------------------------------------------ Erkennung

    void poll() {
        if (!enabled() || !resolveEconomy()) {
            return;
        }
        double eps = plugin.getConfig().getDouble("logs.money.min-change", 0.005);
        List<Change> changes = new ArrayList<>();
        for (Player p : Bukkit.getOnlinePlayers()) {
            double bal = balance(p);
            if (Double.isNaN(bal)) {
                continue;
            }
            Double prev = last.put(p.getUniqueId(), bal);
            if (prev != null && Math.abs(bal - prev) >= eps) {
                changes.add(new Change(p, prev, bal));
            }
        }
        if (changes.isEmpty()) {
            return;
        }
        // Überweisungen: gleich großer Gewinn und Verlust im selben Durchlauf
        String[] counterpart = new String[changes.size()];
        Set<Integer> used = new HashSet<>();
        for (int i = 0; i < changes.size(); i++) {
            for (int j = i + 1; j < changes.size(); j++) {
                if (used.contains(i) || used.contains(j)) {
                    continue;
                }
                double a = changes.get(i).delta();
                double b = changes.get(j).delta();
                if (Math.abs(a) >= eps && Math.abs(a + b) < eps) {
                    counterpart[i] = changes.get(j).player().getName();
                    counterpart[j] = changes.get(i).player().getName();
                    used.add(i);
                    used.add(j);
                }
            }
        }
        long now = System.currentTimeMillis();
        for (int i = 0; i < changes.size(); i++) {
            write(changes.get(i), counterpart[i], now, false);
        }
    }

    private void write(Change c, String counterpart, long time, boolean offline) {
        long window = plugin.getConfig().getLong("logs.money.context-window-ms", 4000L);
        String cmd = offline ? "" : commands.recent(c.player().getUniqueId(), window);
        writer.add(LogWriter.Kind.MONEY, time, c.player().getUniqueId(), c.player().getName(),
                c.oldBalance(), c.newBalance(), cmd == null ? "" : cmd, counterpart == null ? "" : counterpart,
                offline ? 1 : 0);
    }

    void onJoin(Player p) {
        if (!enabled()) {
            return;
        }
        double bal = balance(p);
        if (Double.isNaN(bal)) {
            return; // Economy noch nicht bereit - der erste Durchlauf setzt den Startwert
        }
        Double before = persisted.get(p.getUniqueId());
        double eps = plugin.getConfig().getDouble("logs.money.min-change", 0.005);
        if (before != null && Math.abs(bal - before) >= eps) {
            write(new Change(p, before, bal), null, System.currentTimeMillis(), true);
        }
        last.put(p.getUniqueId(), bal);
    }

    void onQuit(Player p) {
        if (!enabled()) {
            return;
        }
        double bal = balance(p);
        if (!Double.isNaN(bal)) {
            Double prev = last.get(p.getUniqueId());
            double eps = plugin.getConfig().getDouble("logs.money.min-change", 0.005);
            if (prev != null && Math.abs(bal - prev) >= eps) {
                write(new Change(p, prev, bal), null, System.currentTimeMillis(), false);
            }
            persisted.put(p.getUniqueId(), bal);
            dirty = true;
        }
        last.remove(p.getUniqueId());
    }

    // ------------------------------------------------------------------ Persistenz der letzten Kontostände

    private void loadBalances() {
        if (!balanceFile.exists()) {
            return;
        }
        try {
            for (String line : Files.readAllLines(balanceFile.toPath(), StandardCharsets.UTF_8)) {
                String[] p = line.split("\t", -1);
                if (p.length < 2) {
                    continue;
                }
                try {
                    persisted.put(UUID.fromString(p[0]), Double.parseDouble(p[1]));
                } catch (IllegalArgumentException ignored) {
                    // kaputte Zeile
                }
            }
        } catch (IOException ex) {
            plugin.getLogger().warning("balances.tsv konnte nicht gelesen werden: " + ex.getMessage());
        }
    }

    private String serialize() {
        // Online-Spieler: aktuellster bekannter Stand (falls der Server abstürzt, entstehen keine Doppel-Einträge)
        persisted.putAll(last);
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<UUID, Double> e : persisted.entrySet()) {
            sb.append(e.getKey()).append('\t').append(e.getValue()).append('\n');
        }
        return sb.toString();
    }

    void saveAsync() {
        if (!enabled() || (!dirty && last.isEmpty())) {
            return;
        }
        dirty = false;
        String data = serialize();
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> FileUtil.writeAtomic(balanceFile, data, plugin.getLogger()));
    }

    void shutdown() {
        if (!enabled()) {
            return;
        }
        for (Player p : Bukkit.getOnlinePlayers()) {
            onQuit(p);
        }
        FileUtil.writeAtomic(balanceFile, serialize(), plugin.getLogger());
    }
}
