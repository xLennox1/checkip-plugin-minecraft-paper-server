package de.checkip;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

/** /checkip <Name> | /checkip import | /checkip reload */
final class CheckIpCommand implements TabExecutor {
    private final CheckIpPlugin plugin;
    private final LogCommands logCommands;

    CheckIpCommand(CheckIpPlugin plugin) {
        this.plugin = plugin;
        this.logCommands = new LogCommands(plugin);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        Msg msg = plugin.msg();
        if (args.length == 0) {
            if (!sender.hasPermission("checkip.use")) {
                msg.send(sender, "no-permission");
                return true;
            }
            msg.send(sender, "usage");
            return true;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        if (sub.equals("money") || sub.equals("cmd")) {
            if (args.length < 2 || !args[1].equalsIgnoreCase("log")) {
                msg.send(sender, "usage-checkip-log", "%type%", sub);
                return true;
            }
            logCommands.execute(sender, sub.equals("money"), Arrays.copyOfRange(args, 2, args.length), true);
            return true;
        }
        if (!sender.hasPermission("checkip.use")) {
            msg.send(sender, "no-permission");
            return true;
        }
        if (sub.equals("import") || sub.equals("reload")) {
            if (!sender.hasPermission("checkip.admin")) {
                msg.send(sender, "no-permission");
                return true;
            }
            if (sub.equals("import")) {
                plugin.audit(sender.getName(), "login-import", "command=/checkip import");
                plugin.importer().start(sender);
            } else {
                plugin.audit(sender.getName(), "config-reload", "command=/checkip reload");
                plugin.reloadAll();
                msg.send(sender, "reloaded");
            }
            return true;
        }
        show(sender, args[0]);
        return true;
    }

    private long lastSeen(UUID id) {
        IpStore.Entry e = plugin.store().entry(id);
        return e == null ? 0L : e.lastSeen();
    }

    private void show(CommandSender sender, String name) {
        Msg msg = plugin.msg();
        IpStore store = plugin.store();
        VpnChecker vpn = plugin.vpn();

        UUID target = null;
        Player online = Bukkit.getPlayerExact(name);
        if (online != null && store.entry(online.getUniqueId()) != null) {
            target = online.getUniqueId();
        }
        if (target == null) {
            target = store.findByName(name);
        }
        IpStore.Entry entry = target == null ? null : store.entry(target);
        if (entry == null) {
            msg.send(sender, "unknown-player", "%name%", name);
            return;
        }
        if (entry.ips().isEmpty()) {
            msg.send(sender, "no-ip-data", "%name%", entry.name());
            return;
        }
        boolean showIps = plugin.getConfig().getBoolean("show-ips", false)
                && sender.hasPermission("checkip.showip");
        plugin.audit(sender.getName(), "checkip-view",
                "player=" + entry.name() + "; showIps=" + showIps);
        final UUID targetId = target;

        // Unbekannte IPs im Hintergrund auf VPN/Proxy prüfen lassen (Ergebnis steht beim nächsten Aufruf bereit)
        for (String ip : entry.ips().keySet()) {
            vpn.request(ip, null);
        }

        int depth = Math.max(1, Math.min(5, plugin.getConfig().getInt("max-depth", 1)));
        boolean ignoreVpn = vpn.enabled() && plugin.getConfig().getBoolean("vpn.ignore-vpn-ips-in-links", true);
        IpStore.LinkResult result = store.linked(targetId, depth, plugin.ignoredIps(), ip -> ignoreVpn && vpn.isFlagged(ip));

        List<IpStore.Link> certain = new ArrayList<>(result.certain());
        List<IpStore.Link> uncertain = plugin.getConfig().getBoolean("vpn.show-uncertain", true)
                ? new ArrayList<>(result.uncertain()) : new ArrayList<>();
        Comparator<IpStore.Link> recent = Comparator.<IpStore.Link>comparingInt(IpStore.Link::depth)
                .thenComparingLong(l -> -lastSeen(l.uuid()));
        certain.sort(recent);
        uncertain.sort(recent);

        // Bann-Status: erst die schnelle Server-Bannliste, danach (falls vorhanden) LiteBans im Hintergrund
        List<UUID> check = new ArrayList<>();
        check.add(targetId);
        for (int i = 0; i < Math.min(100, certain.size()); i++) {
            check.add(certain.get(i).uuid());
        }
        for (int i = 0; i < Math.min(100, uncertain.size()); i++) {
            check.add(uncertain.get(i).uuid());
        }
        Set<UUID> banned = new HashSet<>();
        for (UUID id : check) {
            if (plugin.bans().vanilla(id)) {
                banned.add(id);
            }
        }
        if (plugin.bans().liteBansAvailable()) {
            List<UUID> toCheck = new ArrayList<>(check);
            toCheck.removeAll(banned);
            Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
                Set<UUID> extra = new HashSet<>();
                for (UUID id : toCheck) {
                    if (plugin.bans().liteBans(id)) {
                        extra.add(id);
                    }
                }
                Bukkit.getScheduler().runTask(plugin, () -> {
                    banned.addAll(extra);
                    render(sender, targetId, entry, certain, uncertain, banned);
                });
            });
        } else {
            render(sender, targetId, entry, certain, uncertain, banned);
        }
    }

    private void render(CommandSender sender, UUID target, IpStore.Entry entry, List<IpStore.Link> certain,
                        List<IpStore.Link> uncertain, Set<UUID> banned) {
        Msg msg = plugin.msg();
        IpStore store = plugin.store();
        long now = System.currentTimeMillis();

        // Gebannte Accounts zuerst
        Comparator<IpStore.Link> bannedFirst = Comparator.<IpStore.Link>comparingInt(l -> banned.contains(l.uuid()) ? 0 : 1)
                .thenComparingInt(IpStore.Link::depth)
                .thenComparingLong(l -> -lastSeen(l.uuid()));
        certain.sort(bannedFirst);
        uncertain.sort(bannedFirst);

        Map<String, String> ph = Msg.ph(
                "%name%", entry.name(),
                "%status%", status(target, banned),
                "%first%", Fmt.date(entry.firstSeen()),
                "%last%", Fmt.date(entry.lastSeen()),
                "%ago%", ago(target, entry.lastSeen(), now),
                "%count%", entry.ips().size());
        sender.sendMessage(msg.plain("header", ph));
        sender.sendMessage(msg.plain("player-line", ph));
        sender.sendMessage(msg.plain("seen-line", ph));

        VpnChecker vpn = plugin.vpn();
        if (plugin.getConfig().getBoolean("show-ips", false) && sender.hasPermission("checkip.showip")) {
            List<String> ips = new ArrayList<>();
            for (String ip : entry.ips().keySet()) {
                ips.add(vpn.isFlagged(ip) ? ip + " &c(VPN)&f" : ip);
            }
            ph.put("%ips%", String.join(", ", ips));
            sender.sendMessage(msg.plain("ips-line", ph));
        }
        sender.sendMessage(vpnLine(entry));

        // Zusammenfassung: gebannte Accounts
        List<String> bannedNames = new ArrayList<>();
        for (UUID id : banned) {
            IpStore.Entry e = store.entry(id);
            bannedNames.add(e == null ? id.toString().substring(0, 8) : e.name());
        }
        bannedNames.sort(String.CASE_INSENSITIVE_ORDER);
        if (bannedNames.isEmpty()) {
            sender.sendMessage(msg.plain("banned-none", Msg.ph()));
        } else {
            String names = String.join(", ", bannedNames.subList(0, Math.min(15, bannedNames.size())));
            if (bannedNames.size() > 15) {
                names += " ... (+" + (bannedNames.size() - 15) + ")";
            }
            sender.sendMessage(msg.plain("banned-line", Msg.ph("%count%", bannedNames.size(), "%names%", names)));
        }

        // Sichere Treffer
        int bannedCertain = 0;
        for (IpStore.Link l : certain) {
            if (banned.contains(l.uuid())) {
                bannedCertain++;
            }
        }
        sender.sendMessage(msg.plain("linked-header", Msg.ph("%count%", certain.size(), "%banned%", bannedCertain)));
        if (certain.isEmpty()) {
            sender.sendMessage(msg.plain("none", Msg.ph()));
        } else {
            renderLinks(sender, "linked-line", certain, banned, now, link -> {
                if (link.depth() == 1) {
                    return Msg.apply(msg.raw("info-direct"), Msg.ph("%count%", link.sharedIps().size()));
                }
                IpStore.Entry via = store.entry(link.via());
                return Msg.apply(msg.raw("info-indirect"), Msg.ph("%via%", via == null ? "?" : via.name()));
            });
        }

        // Unsichere Treffer: nur über VPN/Proxy-IPs
        if (!uncertain.isEmpty()) {
            sender.sendMessage(msg.plain("uncertain-header", Msg.ph("%count%", uncertain.size())));
            renderLinks(sender, "uncertain-line", uncertain, banned, now,
                    link -> Msg.apply(msg.raw("info-vpn"), Msg.ph("%count%", link.sharedIps().size())));
        }
    }

    private void renderLinks(CommandSender sender, String lineKey, List<IpStore.Link> links, Set<UUID> banned,
                             long now, Function<IpStore.Link, String> info) {
        Msg msg = plugin.msg();
        IpStore store = plugin.store();
        int max = Math.max(1, plugin.getConfig().getInt("max-list", 40));
        int shown = 0;
        for (IpStore.Link link : links) {
            if (shown++ >= max) {
                sender.sendMessage(msg.plain("more", Msg.ph("%count%", links.size() - max)));
                break;
            }
            IpStore.Entry le = store.entry(link.uuid());
            if (le == null) {
                continue;
            }
            Map<String, String> lph = Msg.ph(
                    "%status%", status(link.uuid(), banned),
                    "%last%", Fmt.date(le.lastSeen()),
                    "%ago%", ago(link.uuid(), le.lastSeen(), now),
                    "%info%", info.apply(link));
            Component nameComponent = Component.text(le.name(), NamedTextColor.WHITE)
                    .clickEvent(ClickEvent.runCommand("/checkip " + le.name()))
                    .hoverEvent(msg.plain("hover", Msg.ph("%name%", le.name())));
            // %name% bleibt bewusst im Text und wird durch die klickbare Komponente ersetzt
            sender.sendMessage(msg.plain(lineKey, lph)
                    .replaceText(b -> b.matchLiteral("%name%").replacement(nameComponent)));
        }
    }

    private Component vpnLine(IpStore.Entry entry) {
        Msg msg = plugin.msg();
        VpnChecker vpn = plugin.vpn();
        if (!vpn.enabled()) {
            return msg.plain("vpn-line-off", Msg.ph());
        }
        int total = 0;
        int flagged = 0;
        int unknown = 0;
        String info = "";
        for (String ip : entry.ips().keySet()) {
            if (!VpnChecker.isPublic(ip)) {
                continue;
            }
            total++;
            switch (vpn.state(ip)) {
                case FLAGGED -> {
                    flagged++;
                    if (info.isEmpty()) {
                        info = vpn.info(ip);
                    }
                }
                case UNKNOWN -> unknown++;
                default -> {
                }
            }
        }
        Map<String, String> ph = Msg.ph("%flagged%", flagged, "%total%", total, "%info%", Fmt.safe(info));
        if (flagged > 0) {
            return msg.plain("vpn-line-yes", ph);
        }
        return msg.plain(unknown > 0 ? "vpn-line-unknown" : "vpn-line-no", ph);
    }

    private String status(UUID uuid, Set<UUID> banned) {
        Msg msg = plugin.msg();
        String s = Bukkit.getPlayer(uuid) != null ? msg.raw("online") : msg.raw("offline");
        if (banned.contains(uuid)) {
            s += " " + msg.raw("banned");
        }
        return s;
    }

    private String ago(UUID uuid, long lastSeen, long now) {
        return Bukkit.getPlayer(uuid) != null ? plugin.msg().raw("now") : Fmt.ago(lastSeen, now);
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 2 && (args[0].equalsIgnoreCase("money") || args[0].equalsIgnoreCase("cmd"))) {
            String permission = args[0].equalsIgnoreCase("money") ? "checkip.moneylog" : "checkip.cmdlog";
            if (sender.hasPermission(permission) && "log".startsWith(args[1].toLowerCase(Locale.ROOT))) {
                return List.of("log");
            }
            return List.of();
        }
        if (args.length == 3 && args[1].equalsIgnoreCase("log")
                && (args[0].equalsIgnoreCase("money") || args[0].equalsIgnoreCase("cmd"))) {
            String permission = args[0].equalsIgnoreCase("money") ? "checkip.moneylog" : "checkip.cmdlog";
            if (!sender.hasPermission(permission)) {
                return List.of();
            }
            String prefix = args[2].toLowerCase(Locale.ROOT);
            Set<String> names = new HashSet<>();
            for (String name : plugin.store().names()) {
                if (name.toLowerCase(Locale.ROOT).startsWith(prefix)) {
                    names.add(name);
                }
                if (names.size() >= 50) {
                    break;
                }
            }
            return new ArrayList<>(names);
        }
        if (args.length != 1) {
            return List.of();
        }
        String prefix = args[0].toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        if (sender.hasPermission("checkip.moneylog") && "money".startsWith(prefix)) {
            out.add("money");
        }
        if (sender.hasPermission("checkip.cmdlog") && "cmd".startsWith(prefix)) {
            out.add("cmd");
        }
        if (!sender.hasPermission("checkip.use")) {
            return out;
        }
        if (sender.hasPermission("checkip.admin")) {
            for (String s : List.of("import", "reload")) {
                if (s.startsWith(prefix)) {
                    out.add(s);
                }
            }
        }
        Set<String> seen = new HashSet<>();
        for (String name : plugin.store().names()) {
            if (out.size() >= 50) {
                break;
            }
            if (name.toLowerCase(Locale.ROOT).startsWith(prefix) && seen.add(name)) {
                out.add(name);
            }
        }
        return out;
    }
}
