package de.checkip;

import java.text.NumberFormat;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** Formatierung von Zeit, Datum und Geldbeträgen (deutsch). */
final class Fmt {
    private static final ZoneId ZONE = ZoneId.systemDefault();
    private static final DateTimeFormatter FULL = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withZone(ZONE);
    private static final DateTimeFormatter SHORT = DateTimeFormatter.ofPattern("dd.MM. HH:mm:ss").withZone(ZONE);

    private Fmt() {
    }

    static String date(long ms) {
        return ms <= 0L || ms == Long.MAX_VALUE ? "-" : FULL.format(Instant.ofEpochMilli(ms));
    }

    static String time(long ms) {
        return ms <= 0L ? "-" : SHORT.format(Instant.ofEpochMilli(ms));
    }

    /** z. B. 1.234,50 */
    static String money(double value) {
        NumberFormat nf = NumberFormat.getNumberInstance(Locale.GERMANY);
        nf.setMinimumFractionDigits(2);
        nf.setMaximumFractionDigits(2);
        return nf.format(value);
    }

    /** Spieler-Eingaben (z. B. Befehle) dürfen keine Farbcodes in unsere Nachrichten einschleusen. */
    static String safe(String text) {
        return text == null ? "" : text.replace('&', '\uFF06').replace('\u00A7', '?');
    }

    static String ago(long ms, long now) {
        if (ms <= 0L || ms == Long.MAX_VALUE) {
            return "-";
        }
        long s = Math.max(0L, (now - ms) / 1000L);
        if (s < 60) {
            return "vor " + s + " Sek.";
        }
        long m = s / 60;
        if (m < 60) {
            return "vor " + m + " Min.";
        }
        long h = m / 60;
        if (h < 24) {
            return "vor " + h + " Std.";
        }
        long d = h / 24;
        if (d < 60) {
            return "vor " + d + (d == 1 ? " Tag" : " Tagen");
        }
        if (d < 730) {
            long months = d / 30;
            return "vor " + months + (months == 1 ? " Monat" : " Monaten");
        }
        return "vor " + (d / 365) + " Jahren";
    }
}
