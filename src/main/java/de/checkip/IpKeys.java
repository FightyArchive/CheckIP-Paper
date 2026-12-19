package de.checkip;

import com.google.common.net.InetAddresses;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.regex.Pattern;

/** Nur im Server-Thread verwenden. Der Index enthält ausschließlich servergebundene Kennungen. */
final class IpKeys {
    private static final Pattern ID = Pattern.compile("h1_[0-9a-f]{64}");
    private final Mac mac;

    IpKeys(Path directory) throws IOException {
        Files.createDirectories(directory);
        Path path = directory.resolve("ip.key");
        if (Files.notExists(path)) {
            for (String name : new String[]{"data.tsv", "vpn-cache.tsv"}) {
                Path data = directory.resolve(name);
                if (Files.exists(data)) {
                    try (var lines = Files.lines(data)) {
                        if (lines.anyMatch(line -> line.startsWith("h1_") || line.contains("\th1_"))) {
                            throw new IOException("ip.key fehlt. Bitte den Schlüssel aus der Sicherung wiederherstellen.");
                        }
                    }
                }
            }
            byte[] generated = new byte[32];
            new SecureRandom().nextBytes(generated);
            Files.write(path, generated, StandardOpenOption.CREATE_NEW);
        }
        byte[] key = Files.readAllBytes(path);
        if (key.length != 32) {
            throw new IOException("Ungültige ip.key. Bitte den Schlüssel aus der Sicherung wiederherstellen.");
        }
        try {
            mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("HMAC nicht verfügbar", ex);
        }
    }

    static boolean isId(String value) {
        return value != null && ID.matcher(value).matches();
    }

    String header() {
        return "# CheckIP data v2\th1_" + HexFormat.of().formatHex(
                mac.doFinal("CheckIP storage key v2".getBytes(StandardCharsets.UTF_8)));
    }

    String id(String raw) {
        String ip = IpStore.normalize(raw);
        if (ip == null || !InetAddresses.isInetAddress(ip)) {
            return null;
        }
        InetAddress address = InetAddresses.forString(ip);
        if (address.isAnyLocalAddress() || address.isLoopbackAddress()) {
            return null;
        }
        return "h1_" + HexFormat.of().formatHex(mac.doFinal(address.getAddress()));
    }

    String read(String value) {
        return isId(value) ? value : id(value);
    }
}
