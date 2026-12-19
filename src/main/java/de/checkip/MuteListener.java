package de.checkip;

import io.papermc.paper.event.player.AsyncChatEvent;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;

import java.util.Collection;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

final class MuteListener implements Listener {
    private final CheckIpPlugin plugin;
    private final MuteStore mutes;
    private Set<String> blocked;

    MuteListener(CheckIpPlugin plugin) {
        this.plugin = plugin;
        this.mutes = plugin.mutes();
        reload();
    }

    void reload() {
        blocked = labels(plugin.getConfig().getStringList("mutes.blocked-commands"));
    }

    static Set<String> labels(Collection<String> commands) {
        Set<String> names = new HashSet<>();
        for (String command : commands) {
            String name = label(command);
            if (!name.isEmpty()) {
                names.add(name);
            }
        }
        return Set.copyOf(names);
    }

    static String label(String command) {
        String text = command.stripLeading().replaceFirst("^/+", "").stripLeading();
        String root = text.split("\\s+", 2)[0];
        return root.substring(root.lastIndexOf(':') + 1).toLowerCase(Locale.ROOT);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onChat(AsyncChatEvent event) {
        Player player = event.getPlayer();
        if (mutes.active(player.getUniqueId()) != null) {
            event.setCancelled(true);
            if (event.isAsynchronous()) {
                Bukkit.getScheduler().runTask(plugin, () -> remind(player));
            } else {
                remind(player);
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        Player player = event.getPlayer();
        if (mutes.active(player.getUniqueId()) != null && blocked.contains(label(event.getMessage()))) {
            event.setCancelled(true);
            remind(player);
        }
    }

    void remind(Player player) {
        MuteStore.Mute mute = mutes.active(player.getUniqueId());
        if (mute != null && player.isOnline()) {
            plugin.msg().send(player, "mute-active", "%reason%", Fmt.safe(mute.reason()),
                    "%until%", plugin.msg().until(mute.until()));
        }
    }
}
