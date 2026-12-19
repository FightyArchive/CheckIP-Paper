package de.checkip;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

final class ModerationCommand implements TabExecutor {
    static final List<String> ACTIONS = List.of("ban", "unban", "mute", "unmute");
    static final List<String> TIMES = List.of("10m", "30m", "1h", "1d", "7d", "30d", "perm");
    private final CheckIpPlugin plugin;
    private record Target(UUID id, String name) {}

    ModerationCommand(CheckIpPlugin plugin) {
        this.plugin = plugin;
    }

    private Target resolve(String name) {
        if (!name.matches("[a-zA-Z0-9_.*-]{1,16}") || !Privacy.hide(name).equals(name)) {
            return null;
        }
        Player online = Bukkit.getPlayerExact(name);
        if (online != null) {
            return new Target(online.getUniqueId(), online.getName());
        }
        UUID id = plugin.store().findByName(name);
        OfflinePlayer cached = Bukkit.getOfflinePlayerIfCached(name);
        if (cached != null) {
            if (id != null && !id.equals(cached.getUniqueId())) {
                return null; // Bei widersprüchlichen Daten keinen fremden Account treffen.
            }
            return new Target(cached.getUniqueId(), cached.getName() == null ? name : cached.getName());
        }
        return id == null ? null : new Target(id, plugin.store().entry(id).name());
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        return execute(sender, command.getName(), args);
    }

    boolean execute(CommandSender sender, String action, String[] args) {
        Msg msg = plugin.msg();
        if (!ACTIONS.contains(action) || !sender.hasPermission("checkip." + action)) {
            msg.send(sender, "no-permission");
            return true;
        }
        boolean undo = action.startsWith("un");
        if (undo ? args.length != 1 : args.length < 2) {
            msg.send(sender, undo ? "usage-undo" : "usage-penalty", "%action%", action);
            return true;
        }
        long until = 0;
        ReasonBook.Reason preset = null;
        if (!undo) {
            String duration = args[1];
            if (args.length == 2 && !duration.isEmpty() && Character.isLetter(duration.charAt(0))
                    && !duration.equalsIgnoreCase("perm") && !duration.equalsIgnoreCase("permanent")) {
                preset = plugin.reasons().find(action, duration);
                if (preset == null) {
                    msg.send(sender, "reason-unknown");
                    return true;
                }
                duration = preset.duration();
            } else if (args.length >= 3 && args[2].startsWith("#")) {
                preset = args.length == 3 ? plugin.reasons().find(action, args[2].substring(1)) : null;
                if (preset == null) {
                    msg.send(sender, "reason-unknown");
                    return true;
                }
            }
            try {
                until = PenaltyTime.until(duration, System.currentTimeMillis());
            } catch (IllegalArgumentException ex) {
                msg.send(sender, "invalid-time");
                return true;
            }
        }
        Target target = resolve(args[0]);
        if (target == null) {
            msg.send(sender, "unknown-target");
            return true;
        }
        UUID id = target.id();
        if (sender instanceof Player p && p.getUniqueId().equals(id)) {
            msg.send(sender, "no-self");
            return true;
        }
        String reason = undo ? "" : preset != null ? preset.text() : Privacy.singleLine(args.length > 2
                ? String.join(" ", Arrays.copyOfRange(args, 2, args.length))
                : plugin.getConfig().getString("moderation.default-reason", "Regelverstoß"));
        if (!undo && (reason.isBlank() || reason.length() > 160)) {
            msg.send(sender, "invalid-reason");
            return true;
        }
        String actor = sender.getName();
        try {
            switch (action) {
                case "ban" -> {
                    if (!plugin.bans().ban(id, target.name(), until, actor, reason)) {
                        msg.send(sender, "ban-unchanged", "%name%", target.name());
                        return true;
                    }
                }
                case "unban" -> {
                    if (!plugin.bans().unban(id, target.name())) {
                        msg.send(sender, "no-ban", "%name%", target.name());
                        return true;
                    }
                }
                case "mute", "unmute" -> {
                    boolean active = plugin.mutes().active(id) != null;
                    if (active != undo) {
                        msg.send(sender, undo ? "no-mute" : "already-muted", "%name%", target.name());
                        return true;
                    }
                    plugin.mutes().set(id, undo ? null : new MuteStore.Mute(until, actor, reason));
                }
                default -> throw new IllegalStateException();
            }
        } catch (IOException | IllegalArgumentException | IllegalStateException ex) {
            plugin.getLogger().severe("Aktion " + action + " fehlgeschlagen: " + ex.getClass().getSimpleName());
            msg.send(sender, "moderation-failed");
            return true;
        }
        plugin.audit(actor, action, "player=" + target.name() + "; uuid=" + id
                + (undo ? "" : "; until=" + until + "; reason=" + reason)
                + (preset == null ? "" : "; preset=" + preset.id()));
        var values = Msg.ph("%name%", target.name(), "%reason%", Fmt.safe(reason), "%until%", msg.until(until));
        Player online = Bukkit.getPlayer(id);
        if (online != null) {
            switch (action) {
                case "ban" -> online.kick(msg.prefixed("ban-kick", values));
                case "mute" -> online.sendMessage(msg.prefixed("mute-active", values));
                case "unmute" -> online.sendMessage(msg.prefixed("mute-lifted", values));
            }
        }
        sender.sendMessage(msg.prefixed(action + "-done", values));
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        return complete(sender, command.getName(), args);
    }

    List<String> complete(CommandSender sender, String action, String[] args) {
        if (args.length == 0 || !sender.hasPermission("checkip." + action)) {
            return List.of();
        }
        String prefix = args[args.length - 1].toLowerCase(Locale.ROOT);
        if (args.length == 1) {
            return plugin.store().names().stream().filter(n -> n.toLowerCase(Locale.ROOT).startsWith(prefix))
                    .distinct().sorted(String.CASE_INSENSITIVE_ORDER).limit(50).toList();
        }
        if (ReasonBook.TYPES.contains(action) && (args.length == 2 || args.length == 3)) {
            var ids = plugin.reasons().list(action).stream().map(ReasonBook.Reason::id);
            if (args.length == 3 && plugin.reasons().find(action, args[1]) != null) return List.of();
            var choices = args.length == 2 ? java.util.stream.Stream.concat(ids, TIMES.stream())
                    : ids.map(id -> "#" + id);
            return choices.filter(t -> t.startsWith(prefix)).toList();
        }
        return List.of();
    }
}
