package de.checkip;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class PenaltyTime {
    private static final Pattern DURATION = Pattern.compile("([1-9][0-9]{0,9})([smhdw])");

    private PenaltyTime() {}

    /** 0 steht nur bei ausdrücklich gewünschter permanenter Strafe für unbegrenzt. */
    static long until(String input, long now) {
        String text = input.toLowerCase(Locale.ROOT);
        if (text.equals("perm") || text.equals("permanent")) {
            return 0L;
        }
        Matcher match = DURATION.matcher(text);
        if (!match.matches()) {
            throw new IllegalArgumentException("Ungültige Dauer");
        }
        long unit = switch (match.group(2)) {
            case "s" -> 1_000L;
            case "m" -> 60_000L;
            case "h" -> 3_600_000L;
            case "d" -> 86_400_000L;
            case "w" -> 604_800_000L;
            default -> throw new IllegalArgumentException();
        };
        long duration = Long.parseLong(match.group(1)) * unit;
        if (duration > 3650L * 86_400_000L) {
            throw new IllegalArgumentException("Höchstens 3650 Tage");
        }
        return Math.addExact(now, duration);
    }
}
