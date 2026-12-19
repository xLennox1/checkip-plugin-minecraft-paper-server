package de.checkip;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.command.CommandSender;

import java.util.HashMap;
import java.util.Map;

/** Nachrichten aus der config.yml (Abschnitt "messages", Farbcodes mit &). */
final class Msg {
    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacyAmpersand();

    private final CheckIpPlugin plugin;

    Msg(CheckIpPlugin plugin) {
        this.plugin = plugin;
    }

    String raw(String key) {
        String s = plugin.getConfig().getString("messages." + key);
        return s != null ? s : "&c[fehlende Nachricht: " + key + "]";
    }

    static Map<String, String> ph(Object... kv) {
        Map<String, String> map = new HashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            map.put(String.valueOf(kv[i]), String.valueOf(kv[i + 1]));
        }
        return map;
    }

    static String apply(String text, Map<String, String> ph) {
        for (Map.Entry<String, String> e : ph.entrySet()) {
            text = text.replace(e.getKey(), e.getValue());
        }
        return text;
    }

    Component plain(String key, Map<String, String> ph) {
        return LEGACY.deserialize(apply(raw(key), ph));
    }

    Component prefixed(String key, Map<String, String> ph) {
        return LEGACY.deserialize(raw("prefix") + apply(raw(key), ph));
    }

    void send(CommandSender to, String key, Object... kv) {
        to.sendMessage(prefixed(key, ph(kv)));
    }
}
