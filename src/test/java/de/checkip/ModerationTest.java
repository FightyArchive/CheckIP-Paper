package de.checkip;

import com.destroystokyo.paper.profile.PlayerProfile;
import io.papermc.paper.ban.BanListType;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.BanList;
import org.bukkit.Bukkit;
import org.bukkit.ban.ProfileBanList;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ModerationTest {
    @TempDir Path temp;
    private static final UUID ID = UUID.randomUUID();
    private final CheckIpPlugin plugin = mock(CheckIpPlugin.class);
    private final CommandSender staff = mock(CommandSender.class);
    private final Player player = mock(Player.class);
    private final YamlConfiguration config = new YamlConfiguration();
    private MockedStatic<Bukkit> bukkit;
    private IpStore store;
    private MuteStore mutes;
    private ModerationCommand command;
    private IpKeys keys;
    private ReasonBook reasons;

    @BeforeEach
    void prepare() throws Exception {
        bukkit = mockStatic(Bukkit.class);
        try (var reader = new InputStreamReader(getClass().getResourceAsStream("/config.yml"), StandardCharsets.UTF_8)) {
            config.load(reader);
        }
        keys = new IpKeys(temp);
        store = new IpStore(temp.toFile(), Logger.getAnonymousLogger(), keys);
        store.record(ID, "Alex", "192.0.2.7", 1234567890L);
        mutes = new MuteStore(temp.toFile(), Clock.systemUTC());
        command = new ModerationCommand(plugin);
        when(plugin.getConfig()).thenReturn(config);
        when(plugin.getDataFolder()).thenReturn(temp.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        when(plugin.store()).thenReturn(store);
        when(plugin.keys()).thenReturn(keys);
        when(plugin.mutes()).thenReturn(mutes);
        when(plugin.moderation()).thenReturn(command);
        try (var defaults = getClass().getResourceAsStream("/reasons.yml")) {
            Files.copy(defaults, temp.resolve("reasons.yml"));
        }
        reasons = new ReasonBook(temp.resolve("reasons.yml").toFile());
        when(plugin.reasons()).thenReturn(reasons);
        when(plugin.msg()).thenReturn(new Msg(plugin));
        when(staff.getName()).thenReturn("Mod");
        when(player.getUniqueId()).thenReturn(ID);
        when(player.getName()).thenReturn("Alex");
        when(player.isOnline()).thenReturn(true);
        when(player.getServer()).thenReturn(mock(org.bukkit.Server.class));
    }

    @AfterEach
    void close() {
        if (bukkit != null) bukkit.close();
        if (store != null) store.shutdown();
    }

    @Test
    void declaresStaffOnlyCommandsAndNoIpPermission() throws Exception {
        YamlConfiguration yml = new YamlConfiguration();
        try (var reader = new InputStreamReader(getClass().getResourceAsStream("/plugin.yml"), StandardCharsets.UTF_8)) {
            yml.load(reader);
        }
        for (String action : ModerationCommand.ACTIONS) {
            assertEquals("checkip." + action, yml.getString("commands." + action + ".permission"));
            assertEquals("op", yml.getString("permissions.checkip." + action + ".default"));
        }
        assertFalse(yml.contains("permissions.checkip.showip"));
        assertFalse(config.contains("show-ips"));
        assertEquals("3.1.0", yml.getString("version"));
        assertEquals("op", yml.getString("permissions.checkip.reasons.edit.default"));
    }

    @Test
    void defaultsAreScopedAndTabCompletionRespectsPermissions() {
        assertEquals(11, reasons.list("ban").size());
        assertEquals(10, reasons.list("mute").size());
        var check = new CheckIpCommand(plugin);
        assertTrue(check.onTabComplete(staff, null, "", new String[]{"reasons", ""}).isEmpty());
        when(staff.hasPermission("checkip.mute")).thenReturn(true);
        assertEquals(List.of("mute"), check.onTabComplete(staff, null, "", new String[]{"reasons", ""}));
        assertEquals(List.of("spam"), check.onTabComplete(staff, null, "", new String[]{"mute", "Alex", "sp"}));
        assertEquals(List.of("#spam"), command.complete(staff, "mute", new String[]{"Alex", "2h", "#sp"}));
        assertTrue(command.complete(staff, "ban", new String[]{"Alex", "ha"}).isEmpty());
        check.onCommand(staff, null, "", new String[]{"reasons", "set", "mute", "spam", "perm", "Test"});
        assertEquals("30m", reasons.find("mute", "spam").duration());
        check.onCommand(staff, null, "", new String[]{"reasons", "remove", "mute", "spam"});
        assertNotNull(reasons.find("mute", "spam"));
    }

    @Test
    void moderatorCanApplyPresetWithoutPermissionToEdit() {
        when(staff.hasPermission("checkip.mute")).thenReturn(true);
        long start = System.currentTimeMillis();
        command.execute(staff, "mute", new String[]{"Alex", "hacking"});
        command.execute(staff, "mute", new String[]{"Alex", "spam", "extra"});
        command.execute(staff, "mute", new String[]{"Alex", "1h", "#typo"});
        assertNull(mutes.active(ID));
        command.execute(staff, "mute", new String[]{"Alex", "SPAM"});
        var mute = mutes.active(ID);
        assertEquals("Wiederholte Nachrichten im Chat", mute.reason());
        assertTrue(mute.until() >= start + 1_800_000L);
        assertTrue(mute.until() <= System.currentTimeMillis() + 1_800_000L);
        verify(plugin).audit(eq("Mod"), eq("mute"), contains("preset=spam"));
    }

    @Test
    void presetBanUsesProfileAndAllowsDurationOverride() {
        BanChecker bans = mock(BanChecker.class);
        when(plugin.bans()).thenReturn(bans);
        when(staff.hasPermission("checkip.ban")).thenReturn(true);
        command.execute(staff, "ban", new String[]{"Alex", "hacking"});
        verify(bans).ban(eq(ID), eq("Alex"), longThat(t -> t > System.currentTimeMillis() + 29L * 86400000),
                eq("Mod"), eq("Verwendung unerlaubter Spielhilfen"));
        command.execute(staff, "ban", new String[]{"Alex", "perm", "#xray"});
        verify(bans).ban(eq(ID), eq("Alex"), eq(0L), eq("Mod"), eq("Erze mit X-Ray gesucht"));
    }

    @Test
    void ingameChangesSurviveRestartAndLeaveExistingMutesIntact() throws Exception {
        when(staff.hasPermission("checkip.reasons.edit")).thenReturn(true);
        var check = new CheckIpCommand(plugin);
        check.onCommand(staff, null, "", new String[]{"reasons", "set", "mute", "spam", "45m", "Nachricht", "wiederholt"});
        check.onCommand(staff, null, "", new String[]{"gruende", "set", "ban", "neu", "2d", "Fall", "192.0.2.7"});
        assertNull(mutes.active(ID));
        when(staff.hasPermission("checkip.mute")).thenReturn(true);
        command.execute(staff, "mute", new String[]{"Alex", "spam"});
        assertEquals("Nachricht wiederholt", mutes.active(ID).reason());
        var saved = temp.resolve("reasons.yml").toFile();
        var restored = new ReasonBook(saved);
        assertEquals("45m", restored.find("mute", "spam").duration());
        assertEquals("Fall [IP verborgen]", restored.find("ban", "neu").text());
        assertFalse(Files.readString(saved.toPath()).contains("192.0.2.7"));
        check.onCommand(staff, null, "", new String[]{"reasons", "remove", "mute", "spam"});
        assertNull(new ReasonBook(saved).find("mute", "spam"));
        assertEquals("Nachricht wiederholt", mutes.active(ID).reason());
    }

    @Test
    void invalidEditsAndFailedWritesKeepLastValidBook() throws Exception {
        var before = reasons.find("mute", "spam");
        when(staff.hasPermission("checkip.reasons.edit")).thenReturn(true);
        var edit = new ReasonCommand(plugin);
        edit.execute(staff, new String[]{"set", "mute", "spam", "-5h", "Text"});
        edit.execute(staff, new String[]{"set", "mute", "perm", "1h", "Text"});
        edit.execute(staff, new String[]{"set", "mute", "spam", "1h", "a".repeat(161)});
        assertNull(reasons.find("mute", "perm"));
        assertEquals(before, reasons.find("mute", "spam"));
        Files.createDirectory(temp.resolve("reasons.yml.tmp"));
        edit.execute(staff, new String[]{"set", "mute", "spam", "1h", "Änderung"});
        assertEquals(before, reasons.find("mute", "spam"));
        Files.writeString(temp.resolve("reasons.yml"), "ban: {}\nmute: {spam: {duration: xyz, text: Fehler}}");
        assertThrows(java.io.IOException.class, reasons::reload);
        assertEquals(before, reasons.find("mute", "spam"));
        ReasonBook broken = ReasonBook.open(temp.resolve("reasons.yml").toFile(), Logger.getAnonymousLogger());
        assertTrue(broken.list("mute").isEmpty());
        assertThrows(java.io.IOException.class, () -> broken.change(before, false));
        verify(plugin, never()).audit(anyString(), anyString(), anyString());
    }

    @Test
    void clickableEditorOnlySuggestsTheEditCommand() {
        when(staff.hasPermission("checkip.reasons.edit")).thenReturn(true);
        new ReasonCommand(plugin).execute(staff, new String[]{"mute"});
        ArgumentCaptor<Component> lines = ArgumentCaptor.forClass(Component.class);
        verify(staff, atLeastOnce()).sendMessage(lines.capture());
        var click = lines.getAllValues().stream().map(Component::clickEvent).filter(java.util.Objects::nonNull)
                .findFirst().orElseThrow();
        assertEquals(net.kyori.adventure.text.event.ClickEvent.Action.SUGGEST_COMMAND, click.action());
        assertEquals(net.kyori.adventure.text.event.ClickEvent.suggestCommand(
                "/checkip reasons set mute spam 30m Wiederholte Nachrichten im Chat"), click);
    }

    @Test
    void preventsSelfModerationUnknownTargetsAndAccidentalPermanentMutes() {
        when(player.hasPermission("checkip.mute")).thenReturn(true);
        command.execute(player, "mute", new String[]{"Alex", "perm"});
        when(staff.hasPermission("checkip.mute")).thenReturn(true);
        command.execute(staff, "mute", new String[]{"Alex", "3minutes"});
        command.execute(staff, "mute", new String[]{"NoSuchUser", "perm"});
        command.execute(staff, "mute", new String[]{"Alex", "perm", "z".repeat(161)});
        assertNull(mutes.active(ID));
        verify(plugin, never()).audit(anyString(), anyString(), anyString());
    }

    @Test
    void nestedCommandsRequireTheirOwnPermissionsAndWorkOffline() throws Exception {
        CheckIpCommand check = new CheckIpCommand(plugin);
        String[] args = {"mute", "Alex", "perm", "Spam", "im", "Chat"};
        when(staff.hasPermission("checkip.use")).thenReturn(true);
        check.onCommand(staff, null, "checkip", args);
        assertNull(mutes.active(ID));
        assertEquals(List.of(), command.complete(staff, "mute", new String[]{"Al"}));
        when(staff.hasPermission("checkip.mute")).thenReturn(true);
        assertEquals(List.of("Alex"), command.complete(staff, "mute", new String[]{"Al"}));
        check.onCommand(staff, null, "checkip", args);
        assertEquals("Spam im Chat", mutes.active(ID).reason());
        command.execute(staff, "mute", new String[]{"Alex", "15m", "Ersatz"});
        assertEquals(0, mutes.active(ID).until());
        command.execute(staff, "unmute", new String[]{"Alex"});
        assertNotNull(mutes.active(ID));
        when(staff.hasPermission("checkip.unmute")).thenReturn(true);
        command.execute(staff, "unmute", new String[]{"Alex"});
        assertNull(mutes.active(ID));
        assertNull(new MuteStore(temp.toFile(), Clock.systemUTC()).active(ID));
        verify(plugin).audit(eq("Mod"), eq("unmute"), contains(ID.toString()));
    }

    @Test
    void blocksAsyncChatAndNamespacedMessagesButAllowsOtherCommands() throws Exception {
        MuteListener listener = new MuteListener(plugin);
        AsyncChatEvent chat = mock(AsyncChatEvent.class);
        when(chat.getPlayer()).thenReturn(player);
        when(chat.isAsynchronous()).thenReturn(true);
        BukkitScheduler scheduler = mock(BukkitScheduler.class);
        bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
        listener.onChat(chat);
        verify(chat, never()).setCancelled(true);
        mutes.set(ID, new MuteStore.Mute(0, "Mod", "Spam"));
        listener.onChat(chat);
        verify(chat).setCancelled(true);
        verify(scheduler).runTask(eq(plugin), any(Runnable.class));
        for (String message : List.of("/msg Test hi", "/MiNeCrAfT:TeLL Test hi", "/essentials:r hi",
                "/me hi", "/w Test hi", "/teammsg hi", "/tm hi")) {
            PlayerCommandPreprocessEvent event = new PlayerCommandPreprocessEvent(player, message);
            listener.onCommand(event);
            assertTrue(event.isCancelled(), message);
        }
        var allowed = new PlayerCommandPreprocessEvent(player, "/spawn");
        listener.onCommand(allowed);
        assertFalse(allowed.isCancelled());
        mutes.set(ID, null);
        var unlocked = new PlayerCommandPreprocessEvent(player, "/msg Test hi");
        listener.onCommand(unlocked);
        assertFalse(unlocked.isCancelled());
    }

    @Test
    void banUsesExactProfileKicksAndUnbansOnlyWithPermission() {
        ProfileBanList profiles = mock(ProfileBanList.class);
        BanList<PlayerProfile> list = profiles;
        PlayerProfile profile = mock(PlayerProfile.class);
        bukkit.when(() -> Bukkit.getBanList(BanListType.PROFILE)).thenReturn(profiles);
        bukkit.when(() -> Bukkit.createProfileExact(ID, "Alex")).thenReturn(profile);
        bukkit.when(() -> Bukkit.getPlayerExact("Alex")).thenReturn(player);
        bukkit.when(() -> Bukkit.getPlayer(ID)).thenReturn(player);
        when(plugin.bans()).thenReturn(new BanChecker(plugin));
        when(list.isBanned(profile)).thenReturn(false, true, true, true, false);
        String[] args = {"Alex", "7d", "Spam", "192.0.2.9"};
        command.execute(staff, "ban", args);
        verifyNoInteractions(profiles);
        when(staff.hasPermission("checkip.ban")).thenReturn(true);
        long now = System.currentTimeMillis();
        command.execute(staff, "ban", args);
        command.execute(staff, "ban", args);
        ArgumentCaptor<Date> until = ArgumentCaptor.forClass(Date.class);
        verify(list).addBan(eq(profile), eq("Spam [IP verborgen]"), until.capture(), eq("Mod"));
        assertTrue(until.getValue().getTime() >= now + 604_800_000L);
        assertTrue(until.getValue().getTime() <= System.currentTimeMillis() + 604_800_000L);
        verify(player).kick(any(Component.class));
        verify(plugin).audit(eq("Mod"), eq("ban"), contains("reason=Spam [IP verborgen]"));
        command.execute(staff, "unban", new String[]{"Alex"});
        verify(list, never()).pardon(profile);
        when(staff.hasPermission("checkip.unban")).thenReturn(true);
        command.execute(staff, "unban", new String[]{"Alex"});
        verify(list).pardon(profile);
        verify(plugin).audit(eq("Mod"), eq("unban"), contains(ID.toString()));
    }

    @Test
    void hidesIpsAndKeysEvenForOpsWithLegacyConfigAndShowsMutedAccount() throws Exception {
        when(staff.hasPermission(anyString())).thenReturn(true);
        config.set("show-ips", true);
        config.set("messages.ips-line", "LEAK %ips%");
        config.set("vpn.enabled", true);
        VpnChecker vpn = new VpnChecker(plugin);
        assertFalse(vpn.enabled());
        when(plugin.vpn()).thenReturn(vpn);
        when(plugin.bans()).thenReturn(mock(BanChecker.class));
        store.record(UUID.randomUUID(), "Sam", "192.0.2.7", 1234567890L);
        mutes.set(ID, new MuteStore.Mute(0, "Mod", "Spam"));
        new CheckIpCommand(plugin).onCommand(staff, null, "checkip", new String[]{"Alex"});
        ArgumentCaptor<Component> out = ArgumentCaptor.forClass(Component.class);
        verify(staff, atLeastOnce()).sendMessage(out.capture());
        var lines = out.getAllValues().stream().map(PlainTextComponentSerializer.plainText()::serialize).toList();
        String visible = String.join("\n", lines);
        assertTrue(visible.contains("[stumm]"));
        assertTrue(visible.contains("Sam"));
        assertFalse(visible.contains("192.0.2.7"));
        assertFalse(visible.contains(keys.id("192.0.2.7")));
        assertFalse(visible.contains("LEAK"));
        vpn.shutdown();
    }

    @Test
    @SuppressWarnings("unchecked")
    void showsReasonsOnlyWithModerationPermissionAndRedactsForeignBanReasons() throws Exception {
        when(staff.hasPermission("checkip.use")).thenReturn(true);
        BanChecker bans = mock(BanChecker.class);
        org.bukkit.BanEntry<PlayerProfile> entry = mock(org.bukkit.BanEntry.class);
        when(entry.getReason()).thenReturn("Altfall 192.0.2.42");
        when(bans.vanilla(ID)).thenReturn(true);
        when(bans.entry(ID, "Alex")).thenReturn(entry);
        when(plugin.bans()).thenReturn(bans);
        VpnChecker vpn = new VpnChecker(plugin);
        when(plugin.vpn()).thenReturn(vpn);
        mutes.set(ID, new MuteStore.Mute(0, "Mod", "Testgrund"));
        CheckIpCommand check = new CheckIpCommand(plugin);
        check.onCommand(staff, null, "checkip", new String[]{"Alex"});
        ArgumentCaptor<Component> first = ArgumentCaptor.forClass(Component.class);
        verify(staff, atLeastOnce()).sendMessage(first.capture());
        assertFalse(first.getAllValues().toString().contains("Testgrund"));
        assertFalse(first.getAllValues().toString().contains("Altfall"));
        clearInvocations(staff);
        when(staff.hasPermission("checkip.mute")).thenReturn(true);
        when(staff.hasPermission("checkip.ban")).thenReturn(true);
        check.onCommand(staff, null, "checkip", new String[]{"Alex"});
        ArgumentCaptor<Component> second = ArgumentCaptor.forClass(Component.class);
        verify(staff, atLeastOnce()).sendMessage(second.capture());
        String text = second.getAllValues().toString();
        assertTrue(text.contains("Testgrund"));
        assertTrue(text.contains("Altfall [IP verborgen]"));
        assertFalse(text.contains("192.0.2.42"));
    }

    @Test
    void massBanRequiresUnchangedPreviewAndHonorsExclusionsAndSelfProtection() {
        UUID sam = UUID.randomUUID();
        UUID robin = UUID.randomUUID();
        store.record(sam, "Sam", "192.0.2.7", 100);
        BanChecker bans = mock(BanChecker.class);
        when(plugin.bans()).thenReturn(bans);
        VpnChecker vpn = new VpnChecker(plugin);
        when(plugin.vpn()).thenReturn(vpn);
        when(player.hasPermission("checkip.massban")).thenReturn(true);
        when(bans.ban(eq(sam), eq("Sam"), eq(0L), eq("Alex"), anyString())).thenReturn(true);
        MassBanCommand bulk = new MassBanCommand(plugin);
        bulk.onCommand(player, null, "massban", new String[]{"Sam"});
        store.record(robin, "Robin", "192.0.2.7", 101);
        bulk.onCommand(player, null, "massban", new String[]{"confirm"});
        verifyNoInteractions(bans);
        bulk.onCommand(player, null, "massban", new String[]{"exclude", "Robin"});
        bulk.onCommand(player, null, "massban", new String[]{"include", "Alex"});
        bulk.onCommand(player, null, "massban", new String[]{"confirm"});
        bulk.onCommand(player, null, "massban", new String[]{"confirm"});
        verify(bans).ban(eq(sam), eq("Sam"), eq(0L), eq("Alex"), anyString());
        verifyNoMoreInteractions(bans);
    }

    @Test
    void protectsAllNewPluginLogs() throws Exception {
        LogWriter logs = new LogWriter(plugin);
        for (LogWriter.Kind kind : LogWriter.Kind.values()) {
            long now = System.currentTimeMillis();
            logs.add(kind, now, ID, "Mod", "/test 192.0.2.7 [2001:db8::abcd]:25565");
            logs.flush();
            String saved = Files.readString(logs.dayFile(kind, now).toPath());
            assertFalse(saved.contains("192.0.2.7"));
            assertFalse(saved.contains("2001:db8"));
            assertTrue(saved.contains("[IP verborgen]"));
        }
    }

    @Test
    void importsRealLoginLinesAndSkipsChatAndCommands() throws Exception {
        Path server = temp.resolve("server");
        Path root = Files.createDirectories(server.resolve("plugins/CheckIP"));
        when(plugin.getDataFolder()).thenReturn(root.toFile());
        when(plugin.isEnabled()).thenReturn(true);
        Path logs = Files.createDirectories(server.resolve("logs"));
        UUID sam = UUID.randomUUID();
        Files.writeString(logs.resolve("latest.log"),
                "[12:31:01] [User Authenticator #1/INFO]: UUID of player Sam is " + sam + "\n"
                + "[12:31:02] [Server thread/INFO]: Sam[/[2001:db8::3]:25565] logged in with entity id 3\n"
                + "[12:31:03] [Server thread/INFO]: Sam[/192.0.2.7:25565] logged in with entity id 4\n"
                + "[12:31:04] [Server thread/INFO]: <Alex> Sam[/192.0.2.8:25565] logged in with entity id 4\n"
                + "[12:31:05] [Server thread/INFO]: Alex issued server command: /me UUID of player Sam is " + ID + "\n");
        BukkitScheduler scheduler = mock(BukkitScheduler.class);
        bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
        org.mockito.stubbing.Answer<Object> run = invocation -> {
            invocation.getArgument(1, Runnable.class).run();
            return null;
        };
        doAnswer(run).when(scheduler).runTaskAsynchronously(eq(plugin), any(Runnable.class));
        doAnswer(run).when(scheduler).runTask(eq(plugin), any(Runnable.class));
        new LogImporter(plugin).start(staff);
        assertEquals(sam, store.findByName("Sam"));
        assertEquals(java.util.Set.of(keys.id("192.0.2.7"), keys.id("2001:db8::3")),
                store.entry(sam).ips().keySet());
    }

    @Test
    void migratesOldVpnCacheAndDiscardsProviderFreeText() throws Exception {
        Path file = temp.resolve("vpn-cache.tsv");
        Files.writeString(file, "192.0.2.7\t1\t0\t0\t1200000000000\tProvider 192.0.2.7\n");
        VpnChecker vpn = new VpnChecker(plugin);
        try {
            vpn.start();
            assertTrue(vpn.isFlagged(keys.id("192.0.2.7")));
            assertEquals("Proxy/VPN", vpn.info(keys.id("192.0.2.7")));
            assertFalse(Files.readString(file).contains("192.0.2.7"));
        } finally {
            vpn.shutdown();
        }
    }
}
