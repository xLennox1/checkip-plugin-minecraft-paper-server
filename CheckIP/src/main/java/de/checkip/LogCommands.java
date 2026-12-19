package de.checkip;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/** /moneylog <Spieler> [Seite] und /cmdlog <Spieler> [Seite] */
final class LogCommands implements TabExecutor {
    private final CheckIpPlugin plugin;

    LogCommands(CheckIpPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        boolean money = command.getName().equalsIgnoreCase("moneylog");
        return execute(sender, money, args, false);
    }

    boolean execute(CommandSender sender, boolean money, String[] args, boolean nested) {
        Msg msg = plugin.msg();
        if (!sender.hasPermission(money ? "checkip.moneylog" : "checkip.cmdlog")) {
            msg.send(sender, "no-permission");
            return true;
        }
        if (args.length == 0) {
            msg.send(sender, nested ? "usage-checkip-log" : money ? "usage-moneylog" : "usage-cmdlog",
                    "%type%", money ? "money" : "cmd");
            return true;
        }
        if (!plugin.getConfig().getBoolean(money ? "logs.money.enabled" : "logs.commands.enabled", true)) {
            msg.send(sender, "logs-disabled");
            return true;
        }
        UUID target = resolve(args[0]);
        if (target == null) {
            msg.send(sender, "unknown-player", "%name%", args[0]);
            return true;
        }
        IpStore.Entry entry = plugin.store().entry(target);
        String name = entry != null ? entry.name() : args[0];
        int page = 1;
        if (args.length > 1) {
            try {
                page = Integer.parseInt(args[1]);
            } catch (NumberFormatException ex) {
                msg.send(sender, nested ? "usage-checkip-log" : money ? "usage-moneylog" : "usage-cmdlog",
                        "%type%", money ? "money" : "cmd");
                return true;
            }
        }
        plugin.audit(sender.getName(), money ? "moneylog-view" : "cmdlog-view",
                "player=" + name + "; page=" + page);
        int max = Math.max(10, plugin.getConfig().getInt("logs.max-entries", 200));
        LogWriter.Kind kind = money ? LogWriter.Kind.MONEY : LogWriter.Kind.COMMANDS;
        int requestedPage = page;
        // Lesen im Hintergrund (Dateien können groß sein), Ausgabe wieder im Main-Thread
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            plugin.logWriter().flush();
            List<String[]> entries = LogReader.read(plugin.logWriter().root(), kind, target, max);
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (money) {
                    showMoney(sender, name, target, requestedPage, entries);
                } else {
                    showCommands(sender, name, requestedPage, entries);
                }
            });
        });
        return true;
    }

    private UUID resolve(String name) {
        Player online = Bukkit.getPlayerExact(name);
        if (online != null) {
            return online.getUniqueId();
        }
        UUID known = plugin.store().findByName(name);
        if (known != null) {
            return known;
        }
        OfflinePlayer off = Bukkit.getOfflinePlayerIfCached(name);
        return off == null ? null : off.getUniqueId();
    }

    private int perPage() {
        return Math.max(1, plugin.getConfig().getInt("logs.page-size", 10));
    }

    private void showMoney(CommandSender s, String name, UUID id, int requestedPage, List<String[]> entries) {
        Msg msg = plugin.msg();
        int perPage = perPage();
        int pages = Math.max(1, (entries.size() + perPage - 1) / perPage);
        int page = Math.max(1, Math.min(pages, requestedPage));
        s.sendMessage(msg.plain("moneylog-header", Msg.ph("%name%", name, "%count%", entries.size(),
                "%page%", page, "%pages%", pages)));
        if (!plugin.money().available()) {
            s.sendMessage(msg.plain("no-economy", Msg.ph()));
        } else {
            double bal = plugin.money().balance(Bukkit.getOfflinePlayer(id));
            if (!Double.isNaN(bal)) {
                s.sendMessage(msg.plain("moneylog-balance", Msg.ph("%balance%", Fmt.money(bal))));
            }
        }
        if (entries.isEmpty()) {
            s.sendMessage(msg.plain("moneylog-empty", Msg.ph("%days%",
                    plugin.getConfig().getInt("logs.money.retention-days", 90))));
            return;
        }
        int from = (page - 1) * perPage;
        int to = Math.min(entries.size(), from + perPage);
        for (int i = from; i < to; i++) {
            String[] e = entries.get(i);
            if (e.length < 8) {
                continue;
            }
            try {
                long ts = Long.parseLong(e[0]);
                double oldBalance = Double.parseDouble(e[3]);
                double newBalance = Double.parseDouble(e[4]);
                double delta = newBalance - oldBalance;
                List<String> ctx = new ArrayList<>();
                if (!e[5].isEmpty()) {
                    ctx.add(Fmt.safe(e[5]));
                }
                if (!e[6].isEmpty()) {
                    ctx.add(msg.raw(delta >= 0 ? "ctx-from" : "ctx-to").replace("%other%", Fmt.safe(e[6])));
                }
                if (e[7].equals("1")) {
                    ctx.add(msg.raw("ctx-offline"));
                }
                String deltaText = (delta >= 0 ? "&a+" : "&c-") + Fmt.money(Math.abs(delta));
                s.sendMessage(msg.plain("moneylog-line", Msg.ph(
                        "%time%", Fmt.time(ts),
                        "%delta%", deltaText,
                        "%balance%", Fmt.money(newBalance),
                        "%context%", String.join(" &8| &7", ctx))));
            } catch (NumberFormatException ignored) {
                // beschädigte Zeile überspringen
            }
        }
        footer(s, "/moneylog " + name, page, pages);
    }

    private void showCommands(CommandSender s, String name, int requestedPage, List<String[]> entries) {
        Msg msg = plugin.msg();
        int perPage = perPage();
        int pages = Math.max(1, (entries.size() + perPage - 1) / perPage);
        int page = Math.max(1, Math.min(pages, requestedPage));
        s.sendMessage(msg.plain("cmdlog-header", Msg.ph("%name%", name, "%count%", entries.size(),
                "%page%", page, "%pages%", pages)));
        if (entries.isEmpty()) {
            s.sendMessage(msg.plain("cmdlog-empty", Msg.ph("%days%",
                    plugin.getConfig().getInt("logs.commands.retention-days", 30))));
            return;
        }
        int from = (page - 1) * perPage;
        int to = Math.min(entries.size(), from + perPage);
        for (int i = from; i < to; i++) {
            String[] e = entries.get(i);
            if (e.length < 9) {
                continue;
            }
            try {
                long ts = Long.parseLong(e[0]);
                String command = e[8];
                boolean blocked = e[7].equals("1");
                Component commandComponent = Component.text(command, NamedTextColor.WHITE)
                        .clickEvent(ClickEvent.copyToClipboard(command))
                        .hoverEvent(msg.plain("cmdlog-hover", Msg.ph("%world%", e[3], "%x%", e[4], "%y%", e[5], "%z%", e[6])));
                s.sendMessage(msg.plain("cmdlog-line", Msg.ph(
                                "%time%", Fmt.time(ts),
                                "%world%", Fmt.safe(e[3]),
                                "%flag%", blocked ? msg.raw("cmdlog-blocked") : ""))
                        .replaceText(b -> b.matchLiteral("%command%").replacement(commandComponent)));
            } catch (NumberFormatException ignored) {
                // beschädigte Zeile überspringen
            }
        }
        footer(s, "/cmdlog " + name, page, pages);
    }

    private void footer(CommandSender s, String baseCommand, int page, int pages) {
        Msg msg = plugin.msg();
        Component prev = page > 1
                ? msg.plain("page-prev", Msg.ph()).clickEvent(ClickEvent.runCommand(baseCommand + " " + (page - 1)))
                : msg.plain("page-prev-off", Msg.ph());
        Component next = page < pages
                ? msg.plain("page-next", Msg.ph()).clickEvent(ClickEvent.runCommand(baseCommand + " " + (page + 1)))
                : msg.plain("page-next-off", Msg.ph());
        s.sendMessage(msg.plain("page-footer", Msg.ph("%page%", page, "%pages%", pages))
                .replaceText(b -> b.matchLiteral("%prev%").replacement(prev))
                .replaceText(b -> b.matchLiteral("%next%").replacement(next)));
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length != 1) {
            return List.of();
        }
        String perm = command.getName().equalsIgnoreCase("moneylog") ? "checkip.moneylog" : "checkip.cmdlog";
        if (!sender.hasPermission(perm)) {
            return List.of();
        }
        String prefix = args[0].toLowerCase(Locale.ROOT);
        Set<String> seen = new HashSet<>();
        List<String> out = new ArrayList<>();
        for (String n : plugin.store().names()) {
            if (out.size() >= 50) {
                break;
            }
            if (n.toLowerCase(Locale.ROOT).startsWith(prefix) && seen.add(n)) {
                out.add(n);
            }
        }
        return out;
    }
}
