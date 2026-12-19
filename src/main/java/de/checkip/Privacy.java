package de.checkip;

import java.util.regex.Pattern;

/** Filter für freie Eingaben und alte Log-Einträge, auch bei Adressen in URLs oder mit Port. */
final class Privacy {
    private static final Pattern ADDRESS = Pattern.compile(
            "(?i)(?:[0-9a-f]{0,4}:){2,}[0-9a-f]{0,4}(?:\\d{0,3}(?:\\.\\d{1,3}){3})?(?:%[\\w.-]+)?"
            + "|(?:\\d{1,3}\\.){3}\\d{1,3}");
    private static final Pattern TIME = Pattern.compile("\\d{1,2}:\\d{2}:\\d{2}");

    private Privacy() {
    }

    static String hide(String value) {
        if (value == null) {
            return "";
        }
        if (value.indexOf('.') < 0 && value.indexOf(':') < 0) {
            return value;
        }
        return ADDRESS.matcher(value).replaceAll(m -> TIME.matcher(m.group()).matches()
                ? m.group() : "[IP verborgen]");
    }

    static String singleLine(String value) {
        return hide(value).replace('\t', ' ').replace('\r', ' ').replace('\n', ' ').strip();
    }
}
