package de.checkip;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.Bukkit;
import org.bukkit.command.PluginCommand;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** CheckIP - Staff-Werkzeuge: Alt-Check mit Bann- und VPN-Anzeige, Money-Log und Befehls-Log. */
public final class CheckIpPlugin extends JavaPlugin {
    private final List<BukkitTask> tasks = new ArrayList<>();

    private IpKeys keys;
    private MuteStore mutes;
    private MuteListener muteListener;
    private ModerationCommand moderation;
    private ReasonBook reasons;
    private IpStore store;
    private Msg msg;
    private LogImporter importer;
    private BanChecker bans;
    private VpnChecker vpn;
    private LogWriter logWriter;
    private CommandLogger commandLogger;
    private MoneyLogger money;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        try {
            var file = new java.io.File(getDataFolder(), "reasons.yml");
            if (!file.exists()) {
                saveResource("reasons.yml", false);
            }
            reasons = ReasonBook.open(file, getLogger());
            keys = new IpKeys(getDataFolder().toPath());
            store = new IpStore(getDataFolder(), getLogger(), keys);
            store.load();
            mutes = new MuteStore(getDataFolder(), Clock.systemUTC());
            vpn = new VpnChecker(this);
            vpn.start();
        } catch (IOException ex) {
            getLogger().severe("CheckIP kann seine Daten nicht laden. " + Privacy.hide(ex.getMessage()));
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }
        msg = new Msg(this);
        importer = new LogImporter(this);
        bans = new BanChecker(this);
        muteListener = new MuteListener(this);
        moderation = new ModerationCommand(this);
        logWriter = new LogWriter(this);
        commandLogger = new CommandLogger(this, logWriter);
        money = new MoneyLogger(this, logWriter, commandLogger);

        Bukkit.getPluginManager().registerEvents(new JoinListener(this), this);
        Bukkit.getPluginManager().registerEvents(commandLogger, this);

        Bukkit.getPluginManager().registerEvents(muteListener, this);
        for (String action : ModerationCommand.ACTIONS) {
            PluginCommand cmd = getCommand(action);
            if (cmd != null) {
                cmd.setExecutor(moderation);
                cmd.setTabCompleter(moderation);
            }
        }

        PluginCommand check = getCommand("checkip");
        if (check != null) {
            CheckIpCommand handler = new CheckIpCommand(this);
            check.setExecutor(handler);
            check.setTabCompleter(handler);
        }
        LogCommands logCommands = new LogCommands(this);
        for (String name : new String[]{"moneylog", "cmdlog"}) {
            PluginCommand cmd = getCommand(name);
            if (cmd != null) {
                cmd.setExecutor(logCommands);
                cmd.setTabCompleter(logCommands);
            }
        }
        PluginCommand massBan = getCommand("massban");
        if (massBan != null) {
            MassBanCommand handler = new MassBanCommand(this);
            massBan.setExecutor(handler);
            massBan.setTabCompleter(handler);
        }

        scheduleTasks();
        for (Player p : Bukkit.getOnlinePlayers()) {
            recordLogin(p); // z. B. nach /reload
            money.onJoin(p);
        }
    }

    @Override
    public void onDisable() {
        for (BukkitTask t : tasks) {
            t.cancel();
        }
        tasks.clear();
        if (money != null) {
            money.shutdown();
        }
        if (logWriter != null) {
            logWriter.flush();
        }
        if (vpn != null) {
            vpn.shutdown();
        }
        if (store != null) {
            store.shutdown();
        }
    }

    private void scheduleTasks() {
        for (BukkitTask t : tasks) {
            t.cancel();
        }
        tasks.clear();

        long autosave = Math.max(10L, getConfig().getLong("autosave-seconds", 60L)) * 20L;
        tasks.add(Bukkit.getScheduler().runTaskTimer(this, () -> {
            try {
                mutes.purge();
            } catch (IOException ex) {
                getLogger().warning("Abgelaufene Mutes konnten nicht aus mutes.tsv entfernt werden.");
            }
            store.saveAsync();
            vpn.saveAsync();
            money.saveAsync();
        }, autosave, autosave));

        tasks.add(Bukkit.getScheduler().runTaskTimerAsynchronously(this, () -> logWriter.flush(), 40L, 40L));

        long poll = Math.max(10L, getConfig().getLong("logs.money.poll-interval-ticks", 40L));
        tasks.add(Bukkit.getScheduler().runTaskTimer(this, () -> money.poll(), poll, poll));

        long sixHours = 20L * 60L * 60L * 6L;
        tasks.add(Bukkit.getScheduler().runTaskTimerAsynchronously(this, () -> {
            logWriter.purge(LogWriter.Kind.MONEY, getConfig().getInt("logs.money.retention-days", 90));
            logWriter.purge(LogWriter.Kind.COMMANDS, getConfig().getInt("logs.commands.retention-days", 30));
            logWriter.purge(LogWriter.Kind.AUDIT, getConfig().getInt("logs.audit.retention-days", 180));
        }, 200L, sixHours));
    }

    void reloadAll() throws IOException {
        reasons.reload();
        reloadConfig();
        vpn.resetQueue();
        muteListener.reload();
        commandLogger.reload();
        scheduleTasks();
    }

    void audit(String actor, String action, String details) {
        if (logWriter != null && getConfig().getBoolean("logs.audit.enabled", true)) {
            logWriter.add(LogWriter.Kind.AUDIT, System.currentTimeMillis(), actor, action, details);
        }
    }

    static String address(Player p) {
        InetSocketAddress addr = p.getAddress();
        return addr == null || addr.getAddress() == null ? null : IpStore.normalize(addr.getAddress().getHostAddress());
    }

    String loginKey(Player player) {
        return keys.id(address(player));
    }

    void recordLogin(Player p) {
        String ip = address(p);
        store.record(p.getUniqueId(), p.getName(), ip, System.currentTimeMillis());
        if (ip != null && getConfig().getBoolean("vpn.check-on-join", true)) {
            vpn.request(ip, p.getUniqueId());
        }
    }

    void checkAltAccounts(Player player) {
        String ip = address(player);
        String key = keys.id(ip);
        if (IpStore.isIgnored(key, ignoredIps()) || vpn.isFlagged(key)) {
            return;
        }

        List<IpStore.Link> links = new ArrayList<>(store.linkedOnIp(player.getUniqueId(), ip));
        if (links.isEmpty()) {
            return;
        }
        links.sort((a, b) -> {
            IpStore.Entry first = store.entry(a.uuid());
            IpStore.Entry second = store.entry(b.uuid());
            int bySeen = Long.compare(second == null ? 0L : second.lastSeen(), first == null ? 0L : first.lastSeen());
            if (bySeen != 0) {
                return bySeen;
            }
            return String.CASE_INSENSITIVE_ORDER.compare(
                    first == null ? "" : first.name(), second == null ? "" : second.name());
        });

        notifyAltAccounts(player, links);

        if (!getConfig().getBoolean("bans.auto-ban-linked-alts", false)
                || (vpn.enabled() && vpn.state(key) != VpnChecker.State.CLEAN)) {
            return;
        }
        List<UUID> banned = new ArrayList<>();
        for (IpStore.Link link : links) {
            if (bans.vanilla(link.uuid())) {
                banned.add(link.uuid());
            }
        }
        if (!banned.isEmpty()) {
            banLinkedAlt(player, banned);
            return;
        }
        if (bans.liteBansAvailable()) {
            UUID playerId = player.getUniqueId();
            Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
                List<UUID> liteBanned = new ArrayList<>();
                for (IpStore.Link link : links) {
                    if (bans.liteBans(link.uuid())) {
                        liteBanned.add(link.uuid());
                    }
                }
                if (!liteBanned.isEmpty()) {
                    Bukkit.getScheduler().runTask(this, () -> {
                        Player online = Bukkit.getPlayer(playerId);
                        if (online == player && key.equals(loginKey(online)) && !vpn.isFlagged(key)) {
                            banLinkedAlt(online, liteBanned);
                        }
                    });
                }
            });
        }
    }

    private void notifyAltAccounts(Player player, List<IpStore.Link> links) {
        List<String> names = new ArrayList<>();
        for (IpStore.Link link : links) {
            IpStore.Entry entry = store.entry(link.uuid());
            if (entry != null) {
                names.add(entry.name());
            }
        }
        String accounts = String.join(", ", names.subList(0, Math.min(10, names.size())));
        if (names.size() > 10) {
            accounts += " ... (+" + (names.size() - 10) + ")";
        }
        Component message = msg.prefixed("alt-detected",
                Msg.ph("%player%", player.getName(), "%count%", links.size(), "%accounts%", accounts))
                .clickEvent(ClickEvent.runCommand("/checkip " + player.getName()));
        for (Player staff : Bukkit.getOnlinePlayers()) {
            if (staff.hasPermission("checkip.notify")) {
                staff.sendMessage(message);
            }
        }
        getLogger().info("Alt-Treffer bei " + player.getName() + ": " + accounts);
    }

    private void banLinkedAlt(Player player, List<UUID> bannedAccounts) {
        if (!getConfig().getBoolean("bans.auto-ban-linked-alts", false)
                || bans.vanilla(player.getUniqueId())) {
            return;
        }
        List<String> names = new ArrayList<>();
        for (UUID id : bannedAccounts) {
            IpStore.Entry entry = store.entry(id);
            names.add(entry == null ? id.toString() : entry.name());
        }
        String reason = getConfig().getString("bans.auto-ban-reason", "Alt eines gebannten Accounts");
        if (!bans.ban(player.getUniqueId(), player.getName(), 0, getName(), reason)) {
            return;
        }
        player.kick(msg.prefixed("alt-auto-banned", Msg.ph("%accounts%", "–")));
        audit("CheckIP", "auto-ban-alt", "player=" + player.getName() + "; linkedBanned=" + String.join(",", names));
        getLogger().warning(player.getName() + " wurde automatisch gebannt: gleiche IP wie gebannter Account "
                + String.join(", ", names));
    }

    /** Meldet dem Team, dass ein Spieler mit VPN/Proxy-IP online ist. Läuft im Main-Thread. */
    void notifyVpn(UUID id, String info) {
        Player p = Bukkit.getPlayer(id);
        if (p == null) {
            return;
        }
        autoBanVpn(p, info);
        if (!getConfig().getBoolean("vpn.notify-staff", true)) {
            return;
        }
        Component message = msg.prefixed("vpn-notify", Msg.ph("%name%", p.getName(), "%info%", Fmt.safe(info.isEmpty() ? "?" : info)))
                .clickEvent(ClickEvent.runCommand("/checkip " + p.getName()));
        for (Player staff : Bukkit.getOnlinePlayers()) {
            if (staff.hasPermission("checkip.notify")) {
                staff.sendMessage(message);
            }
        }
        getLogger().info(p.getName() + " nutzt ein VPN/Proxy (" + info + ")");
    }

    private void autoBanVpn(Player player, String info) {
        if (!getConfig().getBoolean("vpn.auto-ban-players", false)
                || bans.vanilla(player.getUniqueId())) {
            return;
        }
        String reason = getConfig().getString("vpn.auto-ban-reason", "VPN/Proxy erkannt");
        if (!bans.ban(player.getUniqueId(), player.getName(), 0, getName(), reason)) {
            return;
        }
        player.kick(msg.prefixed("vpn-auto-banned",
                Msg.ph("%info%", Fmt.safe(info.isEmpty() ? "VPN/Proxy" : info))));
        audit("CheckIP", "auto-ban-vpn", "player=" + player.getName() + "; info=" + Fmt.safe(info));
        getLogger().warning(player.getName() + " wurde automatisch gebannt: VPN/Proxy erkannt (" + info + ")");
    }

    Set<String> ignoredIps() {
        Set<String> out = new HashSet<>();
        for (String s : getConfig().getStringList("ignored-ips")) {
            String n = keys.id(s);
            if (n != null) {
                out.add(n);
            }
        }
        return out;
    }

    IpKeys keys() {
        return keys;
    }

    MuteStore mutes() {
        return mutes;
    }

    MuteListener muteListener() {
        return muteListener;
    }

    ModerationCommand moderation() {
        return moderation;
    }

    ReasonBook reasons() {
        return reasons;
    }

    IpStore store() {
        return store;
    }

    Msg msg() {
        return msg;
    }

    LogImporter importer() {
        return importer;
    }

    BanChecker bans() {
        return bans;
    }

    VpnChecker vpn() {
        return vpn;
    }

    LogWriter logWriter() {
        return logWriter;
    }

    MoneyLogger money() {
        return money;
    }
}
