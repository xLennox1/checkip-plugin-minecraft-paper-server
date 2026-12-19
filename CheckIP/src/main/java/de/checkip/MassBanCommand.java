package de.checkip;

import org.bukkit.BanList;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

final class MassBanCommand implements TabExecutor {
    private static final long CONFIRMATION_WINDOW_MILLIS = 30_000L;

    private final CheckIpPlugin plugin;
    private final Map<String, Pending> pending = new HashMap<>();

    private record Pending(UUID target, Set<UUID> accounts, Set<UUID> excluded, long expiresAt) {
        private Pending {
            accounts = Set.copyOf(accounts);
            excluded = Set.copyOf(excluded);
        }
    }

    MassBanCommand(CheckIpPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("checkip.massban")) {
            plugin.msg().send(sender, "no-permission");
            return true;
        }
        if (args.length == 1 && args[0].equalsIgnoreCase("confirm")) {
            confirm(sender);
            return true;
        }
        if (args.length == 2 && (args[0].equalsIgnoreCase("exclude") || args[0].equalsIgnoreCase("include"))) {
            changeExclusion(sender, args[1], args[0].equalsIgnoreCase("exclude"));
            return true;
        }
        if (args.length == 1 && (args[0].equalsIgnoreCase("exclude") || args[0].equalsIgnoreCase("include"))) {
            plugin.msg().send(sender, "usage-massban");
            return true;
        }
        if (args.length != 1) {
            plugin.msg().send(sender, "usage-massban");
            return true;
        }
        preview(sender, args[0]);
        return true;
    }

    private void preview(CommandSender sender, String name) {
        UUID target = null;
        Player online = Bukkit.getPlayerExact(name);
        if (online != null && plugin.store().entry(online.getUniqueId()) != null) {
            target = online.getUniqueId();
        }
        if (target == null) {
            target = plugin.store().findByName(name);
        }
        if (target == null || plugin.store().entry(target) == null
                || plugin.store().entry(target).ips().isEmpty()) {
            plugin.msg().send(sender, "massban-no-data", "%name%", name);
            return;
        }

        Set<UUID> accounts = linkedAccounts(target);
        if (accounts.isEmpty()) {
            plugin.msg().send(sender, "massban-no-links", "%name%", plugin.store().entry(target).name());
            return;
        }
        Pending proposal = new Pending(target, accounts, Set.of(),
                System.currentTimeMillis() + CONFIRMATION_WINDOW_MILLIS);
        pending.put(sender.getName().toLowerCase(Locale.ROOT), proposal);
        sendPreview(sender, proposal);
        IpStore.Entry targetEntry = plugin.store().entry(target);
        plugin.audit(sender.getName(), "massban-preview",
                "target=" + targetEntry.name() + "; accounts=" + String.join(",", accountNames(accounts)));
    }

    private Set<UUID> linkedAccounts(UUID target) {
        IpStore.LinkResult links = plugin.store().linked(
                target, 1, plugin.ignoredIps(), plugin.vpn()::isFlagged);
        Set<UUID> accounts = new HashSet<>();
        for (IpStore.Link link : links.certain()) {
            accounts.add(link.uuid());
        }
        if (!accounts.isEmpty()) {
            accounts.add(target);
        }
        return Set.copyOf(accounts);
    }

    private void changeExclusion(CommandSender sender, String name, boolean exclude) {
        String senderKey = sender.getName().toLowerCase(Locale.ROOT);
        Pending proposal = activePending(senderKey);
        if (proposal == null) {
            plugin.msg().send(sender, "massban-no-pending");
            return;
        }
        UUID account = findAccount(proposal.accounts(), name);
        if (account == null) {
            plugin.msg().send(sender, "massban-not-in-preview", "%name%", name);
            return;
        }

        Set<UUID> excluded = new HashSet<>(proposal.excluded());
        boolean changed = exclude ? excluded.add(account) : excluded.remove(account);
        if (!changed) {
            plugin.msg().send(sender, exclude ? "massban-already-excluded" : "massban-already-included",
                    "%name%", name);
            return;
        }
        Pending updated = new Pending(proposal.target(), proposal.accounts(), excluded,
                System.currentTimeMillis() + CONFIRMATION_WINDOW_MILLIS);
        pending.put(senderKey, updated);
        String targetName = playerName(proposal.target());
        plugin.audit(sender.getName(), exclude ? "massban-exclude" : "massban-include",
                "target=" + targetName + "; account=" + playerName(account));
        plugin.msg().send(sender, exclude ? "massban-excluded" : "massban-included",
                "%name%", playerName(account));
        sendPreview(sender, updated);
    }

    private Pending activePending(String senderKey) {
        Pending proposal = pending.get(senderKey);
        if (proposal != null && proposal.expiresAt() < System.currentTimeMillis()) {
            pending.remove(senderKey);
            return null;
        }
        return proposal;
    }

    private UUID findAccount(Set<UUID> accounts, String name) {
        for (UUID id : accounts) {
            IpStore.Entry entry = plugin.store().entry(id);
            if (entry != null && entry.name().equalsIgnoreCase(name)) {
                return id;
            }
        }
        return null;
    }

    private void confirm(CommandSender sender) {
        String senderKey = sender.getName().toLowerCase(Locale.ROOT);
        Pending proposal = activePending(senderKey);
        if (proposal == null) {
            plugin.msg().send(sender, "massban-no-pending");
            return;
        }

        Set<UUID> currentAccounts = linkedAccounts(proposal.target());
        if (currentAccounts.isEmpty()) {
            pending.remove(senderKey);
            IpStore.Entry target = plugin.store().entry(proposal.target());
            if (target == null) {
                plugin.msg().send(sender, "massban-no-data", "%name%", proposal.target());
            } else {
                plugin.msg().send(sender, "massban-no-links", "%name%", target.name());
            }
            return;
        }
        if (!currentAccounts.equals(proposal.accounts())) {
            Pending updated = new Pending(proposal.target(), currentAccounts, Set.of(),
                    System.currentTimeMillis() + CONFIRMATION_WINDOW_MILLIS);
            pending.put(senderKey, updated);
            plugin.audit(sender.getName(), "massban-preview-refresh",
                    "target=" + playerName(proposal.target()) + "; exclusions-reset=true");
            plugin.msg().send(sender, "massban-preview-changed");
            sendPreview(sender, updated);
            return;
        }

        Set<UUID> selected = new HashSet<>(currentAccounts);
        selected.removeAll(proposal.excluded());
        if (selected.isEmpty()) {
            plugin.msg().send(sender, "massban-no-selected");
            return;
        }

        pending.remove(senderKey);
        String reason = plugin.getConfig().getString("bans.mass-ban-reason", "Massenbann durch CheckIP");
        IpStore.Entry target = plugin.store().entry(proposal.target());
        String targetName = target == null ? proposal.target().toString() : target.name();
        List<String> selectedNames = accountNames(selected);
        List<String> excludedNames = accountNames(proposal.excluded());
        plugin.audit(sender.getName(), "massban-confirm",
                "target=" + targetName + "; accounts=" + String.join(",", selectedNames)
                        + "; excluded=" + String.join(",", excludedNames));
        int bannedCount = 0;
        for (UUID id : selected) {
            IpStore.Entry entry = plugin.store().entry(id);
            if (entry == null || entry.name().isBlank()) {
                continue;
            }
            if (!Bukkit.getBanList(BanList.Type.NAME).isBanned(entry.name())) {
                Bukkit.getBanList(BanList.Type.NAME).addBan(entry.name(), reason, null, sender.getName());
                bannedCount++;
            }
            Player player = Bukkit.getPlayer(id);
            if (player != null) {
                player.kick(plugin.msg().prefixed("massban-kick", Msg.ph()));
            }
        }
        plugin.msg().send(sender, "massban-done", "%count%", bannedCount);
        plugin.audit(sender.getName(), "massban-complete",
                "target=" + targetName + "; newlyBanned=" + bannedCount + "; selected=" + selected.size());
        plugin.getLogger().warning(sender.getName() + " hat per /massban " + bannedCount
                + " Accounts gebannt (Ziel: " + targetName + ").");
    }

    private void sendPreview(CommandSender sender, Pending proposal) {
        Set<UUID> selected = new HashSet<>(proposal.accounts());
        selected.removeAll(proposal.excluded());
        List<String> names = accountNames(selected);
        List<String> excludedNames = accountNames(proposal.excluded());
        plugin.msg().send(sender, "massban-preview",
                "%selected%", names.size(),
                "%names%", names.isEmpty() ? "keine" : String.join(", ", names),
                "%excluded%", excludedNames.size(),
                "%excludedNames%", excludedNames.isEmpty() ? "keine" : String.join(", ", excludedNames));
    }

    private List<String> accountNames(Set<UUID> accounts) {
        List<String> names = new ArrayList<>();
        for (UUID id : accounts) {
            IpStore.Entry entry = plugin.store().entry(id);
            if (entry != null) {
                names.add(entry.name());
            }
        }
        names.sort(Comparator.comparing(s -> s.toLowerCase(Locale.ROOT)));
        return names;
    }

    private String playerName(UUID id) {
        IpStore.Entry entry = plugin.store().entry(id);
        return entry == null ? id.toString() : entry.name();
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 0 || !sender.hasPermission("checkip.massban")) {
            return List.of();
        }
        String prefix = args[args.length - 1].toLowerCase(Locale.ROOT);
        Set<String> names = new HashSet<>();
        if (args.length == 1) {
            for (String action : List.of("confirm", "exclude", "include")) {
                if (action.startsWith(prefix)) {
                    names.add(action);
                }
            }
            for (String name : plugin.store().names()) {
                if (name.toLowerCase(Locale.ROOT).startsWith(prefix)) {
                    names.add(name);
                }
                if (names.size() >= 50) {
                    break;
                }
            }
        } else if (args.length == 2
                && (args[0].equalsIgnoreCase("exclude") || args[0].equalsIgnoreCase("include"))) {
            Pending proposal = activePending(sender.getName().toLowerCase(Locale.ROOT));
            if (proposal != null) {
                for (UUID id : proposal.accounts()) {
                    String name = playerName(id);
                    if (name.toLowerCase(Locale.ROOT).startsWith(prefix)) {
                        names.add(name);
                    }
                }
            }
        }
        return new ArrayList<>(names);
    }
}
