package de.checkip;

import org.bukkit.Bukkit;

import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Erkennt VPN/Proxy/Hosting-IPs über einen Reputations-Dienst (IP_API oder PROXYCHECK).
 * Ergebnisse werden pro IP zwischengespeichert, damit jede IP nur selten angefragt wird. Die Anfragen laufen in
 * einem eigenen Thread mit Mindestabstand (Rate-Limit der Anbieter) - der Server wird nie blockiert.
 */
final class VpnChecker {
    record Result(boolean proxy, boolean hosting, boolean mobile, long checkedAt) {
    }

    enum State { FLAGGED, CLEAN, UNKNOWN }

    private static final Pattern PROXY_BOOL = Pattern.compile("\"proxy\"\\s*:\\s*(true|false)");
    private static final Pattern HOSTING_BOOL = Pattern.compile("\"hosting\"\\s*:\\s*(true|false)");
    private static final Pattern MOBILE_BOOL = Pattern.compile("\"mobile\"\\s*:\\s*(true|false)");
    private static final Pattern PC_PROXY = Pattern.compile("\"proxy\"\\s*:\\s*\"(yes|no)\"");
    private static final Pattern PC_STATUS = Pattern.compile("\"status\"\\s*:\\s*\"(ok|warning)\"");
    private static final Pattern SUCCESS = Pattern.compile("\"status\"\\s*:\\s*\"success\"");

    private record Request(String id, String address, String provider, String apiKey, long delay) {}

    private final CheckIpPlugin plugin;
    private final File file;
    private final Map<String, Result> cache = new ConcurrentHashMap<>();
    private final Set<String> queued = ConcurrentHashMap.newKeySet();
    private final Map<String, Set<UUID>> waiters = new ConcurrentHashMap<>();
    private final LinkedBlockingQueue<Request> queue = new LinkedBlockingQueue<>(1000);
    private HttpClient http; // Nur durch den Worker nach expliziter Freigabe erzeugt.
    private volatile boolean running = true;
    private volatile boolean dirty;
    private volatile long pausedUntil;
    private Thread worker;

    VpnChecker(CheckIpPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "vpn-cache.tsv");
    }

    // ------------------------------------------------------------------ Lebenszyklus

    void start() throws IOException {
        load();
    }

    private void startWorker() {
        if (worker != null || !running) {
            return;
        }
        worker = new Thread(() -> {
            try {
                loop();
            } finally {
                if (http != null) {
                    http.shutdownNow();
                }
            }
        }, "CheckIP-VPN");
        worker.setDaemon(true);
        worker.start();
    }

    void shutdown() {
        running = false;
        resetQueue();
        if (worker != null) {
            worker.interrupt();
        }
        saveNow();
    }

    boolean enabled() {
        String provider = plugin.getConfig().getString("vpn.provider", "PROXYCHECK");
        return running && plugin.getConfig().getBoolean("vpn.allow-external-requests", false)
                && plugin.getConfig().getBoolean("vpn.enabled", true)
                && (provider.equalsIgnoreCase("PROXYCHECK") || (provider.equalsIgnoreCase("IP_API")
                    && !plugin.getConfig().getString("vpn.api-key", "").isBlank()));
    }

    // ------------------------------------------------------------------ Abfrage

    boolean isFlagged(String ip) {
        return state(ip) == State.FLAGGED;
    }

    State state(String ip) {
        Result r = cache.get(ip);
        if (r == null) {
            return State.UNKNOWN;
        }
        boolean flagged = r.proxy()
                || (plugin.getConfig().getBoolean("vpn.flag-hosting", true) && r.hosting())
                || (plugin.getConfig().getBoolean("vpn.flag-mobile", false) && r.mobile());
        return flagged ? State.FLAGGED : State.CLEAN;
    }

    String info(String ip) {
        Result r = cache.get(ip);
        if (r == null) {
            return "";
        }
        return r.proxy() ? "Proxy/VPN" : (r.hosting() ? "Hosting" : (r.mobile() ? "Mobilfunk" : ""));
    }

    /** Öffentliche IP? Private/lokale Adressen werden nie angefragt. */
    static boolean isPublic(String ip) {
        if (ip == null) {
            return false;
        }
        try {
            InetAddress a = com.google.common.net.InetAddresses.forString(ip);
            if (a.isAnyLocalAddress() || a.isLoopbackAddress() || a.isLinkLocalAddress() || a.isSiteLocalAddress()
                    || a.isMulticastAddress()) {
                return false;
            }
            String s = ip.toLowerCase(Locale.ROOT);
            return !(s.startsWith("fc") || s.startsWith("fd"));
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    /**
     * Prüft die IP (falls unbekannt oder veraltet) im Hintergrund. waiter = Spieler, der informiert werden soll,
     * wenn die IP als VPN/Proxy erkannt wird (null = niemand).
     */
    void request(String address, UUID waiter) {
        if (!enabled() || !isPublic(address)) {
            return;
        }
        String id = plugin.keys().id(address);
        if (id == null || plugin.ignoredIps().contains(id)) {
            return;
        }
        Result known = cache.get(id);
        long maxAge = Math.max(1L, plugin.getConfig().getLong("vpn.cache-days", 14L)) * 86_400_000L;
        if (known != null && System.currentTimeMillis() - known.checkedAt() < maxAge) {
            if (waiter != null && isFlagged(id)) {
                plugin.notifyVpn(waiter, info(id));
            }
            return;
        }
        if (waiter != null) {
            waiters.computeIfAbsent(id, k -> ConcurrentHashMap.newKeySet()).add(waiter);
        }
        startWorker();
        if (queued.add(id) && !queue.offer(new Request(id, address,
                plugin.getConfig().getString("vpn.provider", "PROXYCHECK").toUpperCase(Locale.ROOT),
                plugin.getConfig().getString("vpn.api-key", ""),
                Math.max(200L, plugin.getConfig().getLong("vpn.request-delay-ms", 1500L))))) {
            queued.remove(id);
            waiters.remove(id);
        }
    }

    void resetQueue() {
        queue.clear();
        queued.clear();
        waiters.clear();
    }

    private void loop() {
        while (running) {
            Request request;
            try {
                request = queue.poll(1, TimeUnit.SECONDS);
                if (request == null) {
                    continue;
                }
            } catch (InterruptedException ex) {
                return;
            }
            String ip = request.id();
            Result result = null;
            try {
                result = fetch(request);
            } catch (InterruptedException ex) {
                return;
            } catch (Exception ex) {
                plugin.getLogger().fine("VPN-Abfrage fehlgeschlagen (" + ex.getClass().getSimpleName() + ")");
            }
            if (result != null) {
                cache.put(ip, result);
                dirty = true;
            }
            queued.remove(ip);
            Set<UUID> interested = waiters.remove(ip);
            if (result != null && interested != null && plugin.isEnabled()) {
                Bukkit.getScheduler().runTask(plugin, () -> {
                    if (enabled() && isFlagged(ip)) {
                        for (UUID id : interested) {
                            var online = Bukkit.getPlayer(id);
                            if (online != null && ip.equals(plugin.loginKey(online))) {
                                plugin.notifyVpn(id, info(ip));
                            }
                        }
                    }
                });
            }
            try {
                Thread.sleep(Math.max(request.delay(), pausedUntil - System.currentTimeMillis()));
            } catch (InterruptedException ex) {
                return;
            }
        }
    }

    private Result fetch(Request request) throws IOException, InterruptedException {
        String ip = request.address();
        String provider = request.provider();
        String key = request.apiKey();
        String url;
        if (provider.equals("PROXYCHECK")) {
            url = "https://proxycheck.io/v2/" + ip + "?vpn=1&risk=1" + (key.isBlank() ? "" : "&key=" + key);
        } else if (key.isBlank() || !provider.equals("IP_API")) {
            return null;
        } else {
            url = "https://pro.ip-api.com/json/" + ip + "?key=" + key + "&fields=status,message,proxy,hosting,mobile";
        }
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(8))
                .header("User-Agent", "CheckIP-Plugin")
                .GET().build();
        if (http == null) {
            http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        }
        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() == 429) {
            pausedUntil = System.currentTimeMillis() + 60_000L; // Rate-Limit erreicht: eine Minute Pause
            return null;
        }
        if (resp.statusCode() != 200) {
            return null;
        }
        String body = resp.body();
        long now = System.currentTimeMillis();
        if (provider.equals("PROXYCHECK")) {
            if (!PC_STATUS.matcher(body).find()) {
                return null;
            }
            Matcher proxy = PC_PROXY.matcher(body);
            if (!proxy.find()) {
                return null;
            }
            return new Result(proxy.group(1).equals("yes"), false, false, now);
        }
        if (!SUCCESS.matcher(body).find()) {
            return null;
        }
        return new Result(bool(PROXY_BOOL, body), bool(HOSTING_BOOL, body), bool(MOBILE_BOOL, body), now);
    }

    private static boolean bool(Pattern p, String body) {
        Matcher m = p.matcher(body);
        return m.find() && m.group(1).equals("true");
    }

    // ------------------------------------------------------------------ Persistenz

    private void load() throws IOException {
        if (!file.exists()) {
            return;
        }
        boolean migrate = false;
        for (String line : Files.readAllLines(file.toPath(), StandardCharsets.UTF_8)) {
            String[] p = line.split("\t", -1);
            migrate |= p.length != 5 || !IpKeys.isId(p[0]);
            String id = plugin.keys().read(p[0]);
            if (id != null && p.length >= 5) {
                try {
                    cache.put(id, new Result(p[1].equals("1"), p[2].equals("1"),
                            p[3].equals("1"), Long.parseLong(p[4])));
                } catch (NumberFormatException ignored) {
                    // Defekter Cache-Eintrag, beim nächsten Login erneut prüfen.
                }
            }
        }
        if (migrate) {
            FileUtil.writeAtomic(file, serialize());
        }
    }

    private String serialize() {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Result> e : cache.entrySet()) {
            Result r = e.getValue();
            sb.append(e.getKey()).append('\t').append(r.proxy() ? 1 : 0).append('\t').append(r.hosting() ? 1 : 0)
                    .append('\t').append(r.mobile() ? 1 : 0).append('\t').append(r.checkedAt()).append('\n');
        }
        return sb.toString();
    }

    void saveAsync() {
        if (!dirty) {
            return;
        }
        dirty = false;
        String data = serialize();
        if (plugin.isEnabled()) {
            Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> FileUtil.writeAtomic(file, data, plugin.getLogger()));
        } else {
            FileUtil.writeAtomic(file, data, plugin.getLogger());
        }
    }

    private void saveNow() {
        if (dirty) {
            dirty = false;
            FileUtil.writeAtomic(file, serialize(), plugin.getLogger());
        }
    }
}
