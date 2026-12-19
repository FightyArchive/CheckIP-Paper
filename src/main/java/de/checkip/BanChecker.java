package de.checkip;

import com.destroystokyo.paper.profile.PlayerProfile;
import io.papermc.paper.ban.BanListType;
import org.bukkit.BanEntry;
import org.bukkit.BanList;
import org.bukkit.Bukkit;

import java.lang.reflect.Method;
import java.util.Date;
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

    private BanList<PlayerProfile> profiles() {
        return Bukkit.getBanList(BanListType.PROFILE);
    }

    BanEntry<PlayerProfile> entry(UUID id, String name) {
        return profiles().getBanEntry(Bukkit.createProfileExact(id, name));
    }

    /** Genau diese UUID sperren, auch bei inzwischen neu vergebenen Namen. */
    boolean ban(UUID id, String name, long until, String actor, String reason) {
        PlayerProfile profile = Bukkit.createProfileExact(id, name);
        BanList<PlayerProfile> list = profiles();
        if (list.isBanned(profile)) {
            return false;
        }
        Date expires = until == 0 ? null : new Date(until);
        list.addBan(profile, Privacy.singleLine(reason), expires, Privacy.singleLine(actor));
        return list.isBanned(profile);
    }

    boolean unban(UUID id, String name) {
        PlayerProfile profile = Bukkit.createProfileExact(id, name);
        BanList<PlayerProfile> list = profiles();
        if (!list.isBanned(profile)) {
            return false;
        }
        list.pardon(profile);
        return !list.isBanned(profile);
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
            plugin.getLogger().warning("LiteBans-Anbindung nicht möglich: " + ex.getClass().getSimpleName());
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
