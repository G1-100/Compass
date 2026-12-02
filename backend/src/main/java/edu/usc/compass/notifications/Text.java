package edu.usc.compass.notifications;

/** String helpers shared by the notification classes. */
final class Text {

    private Text() {
    }

    /** At most {@code max} code points, which is how Postgres counts VARCHAR length. */
    static String truncate(String value, int max) {
        if (value == null || value.codePointCount(0, value.length()) <= max) {
            return value;
        }
        return value.substring(0, value.offsetByCodePoints(0, max - 1)) + "…";
    }

    /** Collapses line breaks so user-entered text (a team name) cannot add email headers. */
    static String singleLine(String value) {
        return value.replaceAll("[\\r\\n]+", " ").trim();
    }
}
