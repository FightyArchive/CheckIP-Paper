package de.checkip;

import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Nur im Server-Thread. Änderungen werden erst nach erfolgreichem Schreiben sichtbar. */
final class ReasonBook {
    static final List<String> TYPES = List.of("ban", "mute");
    private static final Pattern ID = Pattern.compile("[a-z][a-z0-9_-]{0,23}");

    record Reason(String type, String id, String duration, String text) {
        Reason {
            id = id.toLowerCase(Locale.ROOT);
            duration = duration.toLowerCase(Locale.ROOT);
            text = Privacy.singleLine(text);
            if (!TYPES.contains(type) || !ID.matcher(id).matches() || id.equals("perm")
                    || id.equals("permanent") || text.isBlank() || text.length() > 160) {
                throw new IllegalArgumentException("Ungültige Vorlage");
            }
            PenaltyTime.until(duration, 0);
        }

        String path() {
            return type + "." + id;
        }
    }

    private final File file;
    private List<Reason> reasons = List.of();
    private boolean writable;

    ReasonBook(File file) throws IOException {
        this(file, true);
    }

    private ReasonBook(File file, boolean load) throws IOException {
        this.file = file;
        if (load) reload();
    }

    static ReasonBook open(File file, java.util.logging.Logger logger) throws IOException {
        ReasonBook book = new ReasonBook(file, false);
        try {
            book.reload();
        } catch (IOException ex) {
            logger.severe("Vorlagen deaktiviert. Bitte reasons.yml korrigieren und /checkip reload ausführen.");
        }
        return book;
    }

    void reload() throws IOException {
        var config = new YamlConfiguration();
        var loaded = new java.util.ArrayList<Reason>();
        try {
            config.load(file);
            for (String type : TYPES) {
                var section = config.getConfigurationSection(type);
                if (section == null) {
                    throw new IllegalArgumentException();
                }
                for (String id : section.getKeys(false)) {
                    Reason reason = new Reason(type, id, section.getString(id + ".duration", ""),
                            section.getString(id + ".text", ""));
                    if (!reason.id().equals(id)) {
                        throw new IllegalArgumentException();
                    }
                    loaded.add(reason);
                }
            }
        } catch (InvalidConfigurationException | IllegalArgumentException ex) {
            throw new IOException("Ungültige reasons.yml. Prüfe Kürzel, Dauer und Text der Vorlagen.");
        }
        reasons = List.copyOf(loaded);
        writable = true;
    }

    List<Reason> list(String type) {
        return reasons.stream().filter(r -> r.type().equals(type)).toList();
    }

    Reason find(String type, String id) {
        return reasons.stream().filter(r -> r.type().equals(type) && r.id().equalsIgnoreCase(id))
                .findFirst().orElse(null);
    }

    void change(Reason reason, boolean remove) throws IOException {
        if (!writable) throw new IOException("Vorlagen zuerst neu laden.");
        var next = new java.util.ArrayList<>(reasons);
        Reason old = find(reason.type(), reason.id());
        if (remove) {
            next.remove(old);
        } else if (old == null) {
            next.add(reason);
        } else {
            next.set(next.indexOf(old), reason);
        }
        var config = new YamlConfiguration();
        for (String type : TYPES) {
            config.createSection(type);
        }
        for (Reason r : next) {
            config.set(r.path() + ".duration", r.duration());
            config.set(r.path() + ".text", r.text());
        }
        FileUtil.writeAtomic(file, config.saveToString());
        reasons = List.copyOf(next);
    }
}
