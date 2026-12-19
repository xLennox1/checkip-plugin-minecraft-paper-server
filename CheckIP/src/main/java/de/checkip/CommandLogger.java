package de.checkip;

import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Protokolliert Spieler-Befehle. Befehle aus "logs.commands.ignored" (z. B. /login) werden NIE gespeichert,
 * Befehle aus "logs.commands.redacted" (z. B. /msg) nur ohne Inhalt.
 * Zeile: ts, uuid, name, welt, x, y, z, blockiert(0/1), befehl
 */
final class CommandLogger implements Listener {
    private record Last(String text, long time) {
    }

    private final CheckIpPlugin plugin;
    private final LogWriter writer;
    private final Map<UUID, Last> lastCommand = new HashMap<>();
    private Set<String> ignored = new HashSet<>();
    private Set<String> redacted = new HashSet<>();

    CommandLogger(CheckIpPlugin plugin, LogWriter writer) {
        this.plugin = plugin;
        this.writer = writer;
        reload();
    }

    void reload() {
        ignored = lower(plugin.getConfig().getStringList("logs.commands.ignored"));
        redacted = lower(plugin.getConfig().getStringList("logs.commands.redacted"));
    }

    private static Set<String> lower(Iterable<String> in) {
        Set<String> out = new HashSet<>();
        for (String s : in) {
            String t = s.trim().toLowerCase(Locale.ROOT);
            if (t.startsWith("/")) {
                t = t.substring(1);
            }
            if (!t.isEmpty()) {
                out.add(t);
            }
        }
        return out;
    }

    private static String labelOf(String message) {
        String s = message.startsWith("/") ? message.substring(1) : message;
        int space = s.indexOf(' ');
        if (space >= 0) {
            s = s.substring(0, space);
        }
        int colon = s.indexOf(':');
        if (colon >= 0) {
            s = s.substring(colon + 1);
        }
        return s.toLowerCase(Locale.ROOT);
    }

    /** Der letzte Befehl des Spielers, wenn er höchstens windowMs her ist (für den Kontext im Money-Log). */
    String recent(UUID id, long windowMs) {
        Last l = lastCommand.get(id);
        return l != null && System.currentTimeMillis() - l.time() <= windowMs ? l.text() : null;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onCommand(PlayerCommandPreprocessEvent e) {
        String message = e.getMessage();
        String label = labelOf(message);
        if (label.isEmpty() || ignored.contains(label)) {
            return; // z. B. /login: Passwörter dürfen nie in ein Log
        }
        String shown = redacted.contains(label) ? "/" + label + " [ausgeblendet]" : message;
        if (shown.length() > 300) {
            shown = shown.substring(0, 300) + "...";
        }
        Player p = e.getPlayer();
        long now = System.currentTimeMillis();
        lastCommand.put(p.getUniqueId(), new Last(shown, now));
        if (!plugin.getConfig().getBoolean("logs.commands.enabled", true)) {
            return;
        }
        boolean cancelled = e.isCancelled();
        if (cancelled && !plugin.getConfig().getBoolean("logs.commands.log-cancelled", true)) {
            return;
        }
        var loc = p.getLocation();
        writer.add(LogWriter.Kind.COMMANDS, now, p.getUniqueId(), p.getName(), loc.getWorld().getName(),
                loc.getBlockX(), loc.getBlockY(), loc.getBlockZ(), cancelled ? 1 : 0, shown);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        lastCommand.remove(e.getPlayer().getUniqueId());
    }
}
