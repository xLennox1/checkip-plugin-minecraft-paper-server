package de.checkip;

import org.bukkit.Bukkit;

import java.lang.reflect.Method;
import java.util.UUID;

/**
 * Prüft, ob ein Account gebannt ist: Bannliste des Servers (Vanilla/Paper) und, falls installiert, LiteBans.
 * LiteBans wird per Reflection angesprochen (keine feste Abhängigkeit). Die LiteBans-Abfrage greift auf die
 * Datenbank zu und darf deshalb nur asynchron aufgerufen werden.
 */
final class BanChecker {
    private final CheckIpPlugin plugin;
    private Method liteGet;
    private Method liteIsBanned;
    private boolean liteFailed;

    BanChecker(CheckIpPlugin plugin) {
        this.plugin = plugin;
    }

    /** Schnell, nur Main-Thread: normale Server-Bannliste. */
    boolean vanilla(UUID id) {
        return Bukkit.getOfflinePlayer(id).isBanned();
    }

    boolean liteBansAvailable() {
        if (liteFailed || !plugin.getConfig().getBoolean("bans.litebans", true)
                || !Bukkit.getPluginManager().isPluginEnabled("LiteBans")) {
            return false;
        }
        if (liteIsBanned != null) {
            return true;
        }
        try {
            Class<?> db = Class.forName("litebans.api.Database");
            liteGet = db.getMethod("get");
            liteIsBanned = db.getMethod("isPlayerBanned", UUID.class, String.class);
            return true;
        } catch (ReflectiveOperationException | LinkageError ex) {
            liteFailed = true;
            plugin.getLogger().warning("LiteBans-Anbindung nicht möglich: " + ex);
            return false;
        }
    }

    /** Nur asynchron aufrufen! */
    boolean liteBans(UUID id) {
        try {
            Object database = liteGet.invoke(null);
            Object result = liteIsBanned.invoke(database, id, null);
            return result instanceof Boolean b && b;
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return false;
        }
    }
}
