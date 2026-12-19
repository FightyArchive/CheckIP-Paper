package de.checkip;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class StorageTest {
    @TempDir Path temp;
    private static final UUID FIRST = UUID.randomUUID();
    private static final UUID SECOND = UUID.randomUUID();

    @Test
    void durationsRejectInvalidInputsInsteadOfAccidentallyBanningForever() {
        assertEquals(0, PenaltyTime.until("perm", 100));
        assertEquals(0, PenaltyTime.until("Permanent", 100));
        assertEquals(2_100, PenaltyTime.until("2s", 100));
        assertEquals(60_100, PenaltyTime.until("1m", 100));
        assertEquals(7_200_100, PenaltyTime.until("2H", 100));
        assertEquals(86_400_100, PenaltyTime.until("1d", 100));
        assertEquals(604_800_100, PenaltyTime.until("1w", 100));
        for (String invalid : new String[]{"", "4", "0s", "-1d", "1.5h", "spam", "3660d", "3min",
                "9999999999w", "999999999999999999999999999999999d"}) {
            assertThrows(IllegalArgumentException.class, () -> PenaltyTime.until(invalid, 100), invalid);
        }
    }

    private MuteStore mutesAt(long time) throws IOException {
        return new MuteStore(temp.toFile(), Clock.fixed(Instant.ofEpochMilli(time), ZoneOffset.UTC));
    }

    @Test
    void mutesSurviveRestartExpireExactlyAndCanBeRemoved() throws Exception {
        MuteStore original = mutesAt(100);
        original.set(FIRST, new MuteStore.Mute(200, "Mod", "Spam"));
        original.set(SECOND, new MuteStore.Mute(0, "Mod", "Test\nmit 192.0.2.1"));
        assertEquals("Spam", mutesAt(199).active(FIRST).reason());
        MuteStore restarted = mutesAt(200);
        assertNull(restarted.active(FIRST));
        assertEquals("Test mit [IP verborgen]", restarted.active(SECOND).reason());
        assertFalse(Files.readString(temp.resolve("mutes.tsv")).contains(FIRST.toString()));
        restarted.set(SECOND, null);
        assertNull(mutesAt(201).active(SECOND));
    }

    @Test
    void refusesToOverwriteDamagedMutes() throws Exception {
        Path file = temp.resolve("mutes.tsv");
        Files.writeString(file, "corrupt");
        assertThrows(IOException.class, () -> mutesAt(100));
        assertEquals("corrupt", Files.readString(file));
    }

    @Test
    void failedWriteKeepsPreviousMute() throws Exception {
        MuteStore store = mutesAt(100);
        store.set(FIRST, new MuteStore.Mute(0, "Mod", "Spam"));
        Files.createDirectory(temp.resolve("mutes.tsv.tmp"));
        assertThrows(IOException.class, () -> store.set(FIRST, null));
        assertNotNull(store.active(FIRST));
    }

    @Test
    void avoidsCleartextAndMigratesIpv4AndIpv6Links() throws Exception {
        Path data = temp.resolve("data.tsv");
        Files.writeString(data, "P\t" + FIRST + "\tAlex\t10\t30\nI\t" + FIRST + "\t192.0.2.9\t10\t20\n"
                + "I\t" + FIRST + "\t2001:db8::1\t20\t30\nP\t" + SECOND + "\tSam\t12\t35\n"
                + "I\t" + SECOND + "\t2001:0db8:0:0:0:0:0:1\t12\t35\n");
        IpKeys keys = new IpKeys(temp);
        IpStore store = new IpStore(temp.toFile(), Logger.getAnonymousLogger(), keys);
        store.load();
        assertFalse(Files.readString(data).contains("192.0.2.9"));
        assertFalse(Files.readString(data).contains("2001:"));
        assertEquals(SECOND, store.linkedOnIp(FIRST, "2001:db8::1").getFirst().uuid());
        assertTrue(store.linked(FIRST, 1, Set.of(keys.id("2001:db8::1")), key -> false).certain().isEmpty());
        assertEquals(1, store.linked(FIRST, 1, Set.of(), key -> true).uncertain().size());
        store.record(SECOND, "Sam", "192.0.2.9", 55);
        store.shutdown();
        IpStore next = new IpStore(temp.toFile(), Logger.getAnonymousLogger(), new IpKeys(temp));
        next.load();
        assertEquals(2, next.linked(FIRST, 1, Set.of(), key -> false).certain().getFirst().sharedIps().size());
        assertEquals(55, next.entry(SECOND).lastSeen());
        assertEquals(10, next.entry(FIRST).firstSeen());
        assertEquals(SECOND, next.findByName("sAM"));
        assertTrue(next.entry(FIRST).ips().keySet().stream().allMatch(IpKeys::isId));
        next.shutdown();
        Files.move(temp.resolve("ip.key"), temp.resolve("backup.key"));
        assertThrows(IOException.class, () -> new IpKeys(temp));
    }

    @Test
    void refusesMismatchedKeyAndLeavesDataIntact() throws Exception {
        IpStore first = new IpStore(temp.toFile(), Logger.getAnonymousLogger(), new IpKeys(temp));
        first.record(FIRST, "Alex", "192.0.2.7", 100);
        first.shutdown();
        Path file = temp.resolve("data.tsv");
        String original = Files.readString(file);
        IpStore other = new IpStore(temp.toFile(), Logger.getAnonymousLogger(), new IpKeys(temp.resolve("other")));
        assertThrows(IOException.class, other::load);
        other.shutdown();
        assertEquals(original, Files.readString(file));
    }

    @Test
    void differentServersGetDifferentKeysAndLoopbackIsExcluded() throws Exception {
        IpKeys a = new IpKeys(temp);
        IpKeys b = new IpKeys(temp.resolve("other"));
        assertNotEquals(a.id("192.0.2.1"), b.id("192.0.2.1"));
        assertNull(a.id("127.0.0.1"));
        assertNull(a.id("::1"));
        assertNull(a.id("not-an-address"));
        assertNull(a.id(null));
    }

    @Test
    void redactsAddressesInCommandsAndLegacyLogClipboardText() throws Exception {
        for (String address : new String[]{"192.0.2.77", "2001:db8::12", "::1", "fe80::a%3",
                "::ffff:192.0.2.77", "2001:0db8:ffff:ffff:ffff:ffff:ffff:abcd"}) {
            assertEquals("x [IP verborgen] y", Privacy.hide("x " + address + " y"));
        }
        assertEquals("Sperre 15:10:30", Privacy.hide("Sperre 15:10:30"));
        Path dir = Files.createDirectory(temp.resolve("commands"));
        Files.writeString(dir.resolve("old.tsv"), "123\t" + FIRST + "\tAlex\tworld\t0\t0\t0\t0\t/ban-ip 192.0.2.9\n");
        assertEquals("/ban-ip [IP verborgen]", LogReader.read(temp.toFile(), LogWriter.Kind.COMMANDS, FIRST, 10).getFirst()[8]);
    }
}
