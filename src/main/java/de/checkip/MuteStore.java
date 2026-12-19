package de.checkip;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.time.Clock;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Unveränderliche Snapshots für AsyncChatEvent. Nur der Hauptthread schreibt. */
final class MuteStore {
    record Mute(long until, String actor, String reason) {
        boolean expired(long now) {
            return until != 0 && until <= now;
        }
    }

    private final File file;
    private final Clock clock;
    private volatile Map<UUID, Mute> entries = Map.of();

    MuteStore(File directory, Clock clock) throws IOException {
        this.file = new File(directory, "mutes.tsv");
        this.clock = clock;
        if (file.exists()) {
            Map<UUID, Mute> loaded = new HashMap<>();
            int number = 0;
            for (String line : Files.readAllLines(file.toPath())) {
                number++;
                if (line.isBlank() || line.startsWith("#")) {
                    continue;
                }
                try {
                    String[] fields = line.split("\t", -1);
                    if (fields.length != 4) {
                        throw new IllegalArgumentException();
                    }
                    UUID id = UUID.fromString(fields[0]);
                    Mute mute = new Mute(Long.parseLong(fields[1]), Privacy.singleLine(fields[2]),
                            Privacy.singleLine(fields[3]));
                    if (mute.until < 0 || loaded.putIfAbsent(id, mute) != null) {
                        throw new IllegalArgumentException();
                    }
                } catch (IllegalArgumentException ex) {
                    throw new IOException("Fehler in mutes.tsv, Zeile " + number + ". Original bleibt erhalten.");
                }
            }
            entries = Map.copyOf(loaded);
            purge();
        }
    }

    Mute active(UUID id) {
        Mute mute = entries.get(id);
        return mute == null || mute.expired(clock.millis()) ? null : mute;
    }

    void set(UUID id, Mute mute) throws IOException {
        Map<UUID, Mute> next = new HashMap<>(entries);
        if (mute == null) {
            next.remove(id);
        } else {
            next.put(id, new Mute(mute.until(), Privacy.singleLine(mute.actor()), Privacy.singleLine(mute.reason())));
        }
        commit(next);
    }

    void purge() throws IOException {
        long now = clock.millis();
        if (entries.values().stream().anyMatch(m -> m.expired(now))) {
            Map<UUID, Mute> next = new HashMap<>(entries);
            next.values().removeIf(m -> m.expired(now));
            commit(next);
        }
    }

    private void commit(Map<UUID, Mute> next) throws IOException {
        StringBuilder text = new StringBuilder("# UUID\tAblauf (0 = permanent)\tTeammitglied\tGrund\n");
        next.forEach((id, m) -> text.append(id).append('\t').append(m.until).append('\t')
                .append(m.actor).append('\t').append(m.reason).append('\n'));
        FileUtil.writeAtomic(file, text.toString());
        entries = Map.copyOf(next);
    }
}
