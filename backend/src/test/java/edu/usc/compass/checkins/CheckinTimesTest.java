package edu.usc.compass.checkins;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CheckinTimesTest {

    @Test
    void formatsInLosAngelesTime() {
        assertEquals("Tue, Dec 8, 2026, 3:00 PM PST", CheckinTimes.format(Instant.parse("2026-12-08T23:00:00Z")));
        assertEquals("Mon, Jun 1, 2026, 9:30 AM PDT", CheckinTimes.format(Instant.parse("2026-06-01T16:30:00Z")));
    }
}
