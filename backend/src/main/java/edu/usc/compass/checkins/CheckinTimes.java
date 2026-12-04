package edu.usc.compass.checkins;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** Human-readable check-in times for notification and email text. USC is in Los Angeles. */
final class CheckinTimes {

    private static final DateTimeFormatter FORMAT = DateTimeFormatter
            .ofPattern("EEE, MMM d, yyyy, h:mm a z", Locale.US)
            .withZone(ZoneId.of("America/Los_Angeles"));

    private CheckinTimes() {
    }

    /** For example "Tue, Dec 8, 2026, 3:00 PM PST". */
    static String format(Instant instant) {
        return FORMAT.format(instant);
    }
}
