package de.checkip;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

/**
 * Speichert pro Account (UUID) servergebundene Adresskennungen samt Zeitstempeln und baut daraus einen Index IP -> Accounts.
 * Alle Zugriffe passieren im Main-Thread; nur das Schreiben der Datei läuft asynchron (atomar über tmp-Datei).
 * Dateiformat (tab-getrennt):  P uuid name first last   |   I uuid ip first last
 */
public final class IpStore {

    public static final class IpInfo {
        long first = Long.MAX_VALUE;
        long last = 0L;

        public long first() {
            return first;
        }

        public long last() {
            return last;
        }
    }

    public static final class Entry {
        String name = "?";
        long firstSeen = Long.MAX_VALUE;
        long lastSeen = 0L;
        final Map<String, IpInfo> ips = new LinkedHashMap<>();

        public String name() {
            return name;
        }

        public long firstSeen() {
            return firstSeen;
        }

        public long lastSeen() {
            return lastSeen;
        }

        public Map<String, IpInfo> ips() {
            return Collections.unmodifiableMap(ips);
        }
    }

    /** Ein verknüpfter Account. depth 1 = teilt eine IP mit dem Ziel, depth 2+ = nur indirekt (über "via"). */
    public record Link(UUID uuid, int depth, UUID via, Set<String> sharedIps) {
    }

    private final Logger log;
    private final File file;
    private final IpKeys keys;
    private final Map<UUID, Entry> players = new HashMap<>();
    private final Map<String, Set<UUID>> byIp = new HashMap<>();
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "CheckIP-IO");
        t.setDaemon(true);
        return t;
    });
    private boolean dirty;

    IpStore(File dataFolder, Logger log, IpKeys keys) {
        this.keys = keys;
        this.log = log;
        this.file = new File(dataFolder, "data.tsv");
    }

    // ------------------------------------------------------------------ Aufzeichnen

    public static String normalize(String ip) {
        if (ip == null) {
            return null;
        }
        String s = ip.trim().toLowerCase(Locale.ROOT);
        int scope = s.indexOf('%');
        if (scope > 0) {
            s = s.substring(0, scope);
        }
        return s.isEmpty() ? null : s;
    }

    /** Trägt einen Login ein. Auch für alte Zeitpunkte (Log-Import) geeignet; mehrfaches Eintragen schadet nicht. */
    public void record(UUID uuid, String name, String ip, long time) {
        Entry e = players.computeIfAbsent(uuid, k -> new Entry());
        if (time >= e.lastSeen || "?".equals(e.name)) {
            e.name = clean(name);
        }
        e.firstSeen = Math.min(e.firstSeen, time);
        e.lastSeen = Math.max(e.lastSeen, time);
        String normalized = keys.id(ip);
        if (normalized != null) {
            IpInfo info = e.ips.computeIfAbsent(normalized, k -> new IpInfo());
            info.first = Math.min(info.first, time);
            info.last = Math.max(info.last, time);
            byIp.computeIfAbsent(normalized, k -> new HashSet<>()).add(uuid);
        }
        dirty = true;
    }

    public void touch(UUID uuid, long time) {
        Entry e = players.get(uuid);
        if (e != null && time > e.lastSeen) {
            e.lastSeen = time;
            dirty = true;
        }
    }

    private static String clean(String name) {
        return name == null || name.isBlank() ? "?" : Privacy.singleLine(name);
    }

    // ------------------------------------------------------------------ Abfragen

    public Entry entry(UUID uuid) {
        return players.get(uuid);
    }

    /** Findet den Account zu einem Namen (ohne Groß-/Kleinschreibung). Bei mehreren gewinnt der zuletzt gesehene. */
    public UUID findByName(String name) {
        UUID best = null;
        long bestSeen = -1L;
        for (Map.Entry<UUID, Entry> e : players.entrySet()) {
            if (e.getValue().name.equalsIgnoreCase(name) && e.getValue().lastSeen > bestSeen) {
                best = e.getKey();
                bestSeen = e.getValue().lastSeen;
            }
        }
        return best;
    }

    public List<String> names() {
        List<String> out = new ArrayList<>(players.size());
        for (Entry e : players.values()) {
            out.add(e.name);
        }
        return out;
    }

    public static boolean isIgnored(String ip, Set<String> ignored) {
        return ip == null || ignored.contains(ip);
    }

    public record LinkResult(List<Link> certain, List<Link> uncertain) {
    }

    /** Accounts, die dieselbe IP wie der aktuelle Login des Spielers verwendet haben. */
    public List<Link> linkedOnIp(UUID target, String ip) {
        if (!players.containsKey(target)) {
            return List.of();
        }
        String normalized = keys.id(ip);
        if (normalized == null) {
            return List.of();
        }
        List<Link> out = new ArrayList<>();
        for (UUID other : byIp.getOrDefault(normalized, Set.of())) {
            if (!other.equals(target)) {
                out.add(new Link(other, 1, target, Set.of(normalized)));
            }
        }
        return out;
    }

    /**
     * Verknüpfte Accounts.
     * "certain": über normale IPs (bis maxDepth).
     * "uncertain": nur über IPs, die uncertainIp als VPN/Proxy markiert (nur direkte Treffer - an solchen IPs hängen
     * viele fremde Spieler, deshalb sind sie nur ein Hinweis).
     */
    public LinkResult linked(UUID target, int maxDepth, Set<String> ignored, Predicate<String> uncertainIp) {
        Entry targetEntry = players.get(target);
        if (targetEntry == null) {
            return new LinkResult(List.of(), List.of());
        }
        List<Link> certain = bfs(target, targetEntry, maxDepth, ip -> isIgnored(ip, ignored) || uncertainIp.test(ip));

        Set<UUID> known = new HashSet<>();
        known.add(target);
        for (Link l : certain) {
            known.add(l.uuid());
        }
        Map<UUID, Set<String>> viaVpn = new LinkedHashMap<>();
        for (String ip : targetEntry.ips.keySet()) {
            if (isIgnored(ip, ignored) || !uncertainIp.test(ip)) {
                continue;
            }
            for (UUID other : byIp.getOrDefault(ip, Set.of())) {
                if (!known.contains(other)) {
                    viaVpn.computeIfAbsent(other, k -> new TreeSet<>()).add(ip);
                }
            }
        }
        List<Link> uncertain = new ArrayList<>();
        for (Map.Entry<UUID, Set<String>> e : viaVpn.entrySet()) {
            uncertain.add(new Link(e.getKey(), 1, target, e.getValue()));
        }
        return new LinkResult(certain, uncertain);
    }

    private List<Link> bfs(UUID target, Entry targetEntry, int maxDepth, Predicate<String> skip) {
        Set<UUID> seen = new HashSet<>();
        seen.add(target);
        List<UUID> frontier = List.of(target);
        List<Link> out = new ArrayList<>();
        for (int depth = 1; depth <= maxDepth && !frontier.isEmpty(); depth++) {
            List<UUID> next = new ArrayList<>();
            for (UUID from : frontier) {
                Entry fromEntry = players.get(from);
                if (fromEntry == null) {
                    continue;
                }
                for (String ip : fromEntry.ips.keySet()) {
                    if (skip.test(ip)) {
                        continue;
                    }
                    for (UUID other : byIp.getOrDefault(ip, Set.of())) {
                        if (!seen.add(other)) {
                            continue;
                        }
                        Set<String> shared = new TreeSet<>();
                        Entry otherEntry = players.get(other);
                        if (otherEntry != null) {
                            for (String targetIp : targetEntry.ips.keySet()) {
                                if (otherEntry.ips.containsKey(targetIp) && !skip.test(targetIp)) {
                                    shared.add(targetIp);
                                }
                            }
                        }
                        out.add(new Link(other, depth, from, shared));
                        next.add(other);
                    }
                }
            }
            frontier = next;
        }
        return out;
    }

    // ------------------------------------------------------------------ Laden / Speichern

    public void load() throws IOException {
        if (!file.exists()) {
            return;
        }
        boolean migrate = false;
        int lineNumber = 0;
        for (String line : Files.readAllLines(file.toPath(), StandardCharsets.UTF_8)) {
            lineNumber++;
            if (line.startsWith("# CheckIP data v2\t") && !keys.header().equals(line)) {
                throw new IOException("Die ip.key passt nicht zu data.tsv. Bitte das passende Dateipaar wiederherstellen.");
            }
            if (line.isEmpty() || line.charAt(0) == '#') {
                continue;
            }
            String[] p = line.split("\t", -1);
            try {
                if (p.length != 5) {
                    throw new IllegalArgumentException();
                }
                UUID id = UUID.fromString(p[1]);
                long first = Long.parseLong(p[3]);
                long last = Long.parseLong(p[4]);
                if (p[0].equals("P")) {
                    Entry e = new Entry();
                    e.name = clean(p[2]);
                    e.firstSeen = first;
                    e.lastSeen = last;
                    if (players.putIfAbsent(id, e) != null) {
                        throw new IllegalArgumentException();
                    }
                } else if (p[0].equals("I") && players.containsKey(id)) {
                    migrate |= !IpKeys.isId(p[2]);
                    String key = keys.read(p[2]);
                    if (key == null) {
                        continue; // Loopback oder unbrauchbare alte Adresse
                    }
                    IpInfo info = players.get(id).ips.computeIfAbsent(key, k -> new IpInfo());
                    info.first = Math.min(info.first, first);
                    info.last = Math.max(info.last, last);
                    byIp.computeIfAbsent(key, k -> new HashSet<>()).add(id);
                } else {
                    throw new IllegalArgumentException();
                }
            } catch (IllegalArgumentException ex) {
                throw new IOException("Fehler in data.tsv, Zeile " + lineNumber + ". Original bleibt erhalten.");
            }
        }
        if (migrate) {
            FileUtil.writeAtomic(file, serialize());
        }
        log.info(players.size() + " Accounts und " + byIp.size() + " Adresskennungen geladen.");
    }

    private String serialize() {
        StringBuilder sb = new StringBuilder(keys.header()).append('\n');
        for (Map.Entry<UUID, Entry> e : players.entrySet()) {
            Entry en = e.getValue();
            sb.append("P\t").append(e.getKey()).append('\t').append(en.name).append('\t')
                    .append(en.firstSeen).append('\t').append(en.lastSeen).append('\n');
            for (Map.Entry<String, IpInfo> ip : en.ips.entrySet()) {
                sb.append("I\t").append(e.getKey()).append('\t').append(ip.getKey()).append('\t')
                        .append(ip.getValue().first).append('\t').append(ip.getValue().last).append('\n');
            }
        }
        return sb.toString();
    }

    /** Erzeugt den Datei-Inhalt im Main-Thread und schreibt asynchron. */
    public void saveAsync() {
        if (!dirty) {
            return;
        }
        dirty = false;
        String data = serialize();
        try {
            io.execute(() -> write(data));
        } catch (RejectedExecutionException ex) {
            write(data);
        }
    }

    /** Beim Abschalten: wartet auf laufende Schreibvorgänge und schreibt den neuesten Stand. */
    public void shutdown() {
        String data = dirty ? serialize() : null;
        dirty = false;
        io.shutdown();
        try {
            if (!io.awaitTermination(15, TimeUnit.SECONDS)) {
                log.warning("Schreibvorgang dauert zu lange.");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        if (data != null) {
            write(data);
        }
    }

    private void write(String data) {
        FileUtil.writeAtomic(file, data, log);
    }
}
