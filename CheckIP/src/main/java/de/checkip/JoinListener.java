package de.checkip;

import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

final class JoinListener implements Listener {
    private final CheckIpPlugin plugin;

    JoinListener(CheckIpPlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent e) {
        plugin.recordLogin(e.getPlayer());
        plugin.money().onJoin(e.getPlayer());
        plugin.checkAltAccounts(e.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent e) {
        plugin.store().touch(e.getPlayer().getUniqueId(), System.currentTimeMillis());
        plugin.money().onQuit(e.getPlayer());
    }
}
