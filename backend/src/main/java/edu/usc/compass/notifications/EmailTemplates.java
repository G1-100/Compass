package edu.usc.compass.notifications;

import edu.usc.compass.common.Rules;
import edu.usc.compass.notifications.model.NotificationModels.EmailMessage;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * Builds the subject and plain-text body for every email. Links point at PUBLIC_SITE_URL (the Vercel site),
 * never the servlet host, and never contain session ids, codes or invitation details.
 * Owner: Raegen.
 */
public final class EmailTemplates {

    /** The server does not know a reader's time zone, so times are written in UTC and labeled. */
    private static final DateTimeFormatter WHEN =
            DateTimeFormatter.ofPattern("EEEE, MMM d, yyyy 'at' h:mm a 'UTC'", Locale.US).withZone(ZoneOffset.UTC);

    private EmailTemplates() {
    }

    /** "Your Compass activation code is 123456. It expires in 1 hour." */
    public static EmailMessage activationCode(String code) {
        return new EmailMessage("Your Compass activation code",
                "Your Compass activation code is " + code + ". It expires in " + codeLifetime() + ".\n\n"
                        + "If you did not create a Compass account, you can ignore this email.");
    }

    public static EmailMessage passwordResetCode(String code) {
        return new EmailMessage("Reset your Compass password",
                "Your Compass password reset code is " + code + ". It expires in " + codeLifetime() + ".\n\n"
                        + "If you did not ask to reset your password, you can ignore this email.");
    }

    /** Link is siteUrl + "/invitations" (no token — the invite is matched by email after sign-in). */
    public static EmailMessage invitation(String teamName, String inviterName, String siteUrl) {
        return new EmailMessage(Text.singleLine("You're invited to " + teamName + " on Compass"),
                inviterName + " invited you to join the team " + teamName + " on Compass.\n\n"
                        + "Sign in with this email address to accept or decline:\n"
                        + link(siteUrl, "/invitations") + "\n\n"
                        + "The invitation expires in " + Rules.INVITATION_TTL.toDays() + " days.");
    }

    public static EmailMessage checkinReminder(String teamName, Instant scheduledAt, String location, String siteUrl) {
        String where = location == null || location.isBlank() ? "" : "Location: " + location + "\n";
        return new EmailMessage(Text.singleLine("Check-in reminder: " + teamName),
                "Your " + teamName + " check-in is coming up.\n\n"
                        + "When: " + WHEN.format(scheduledAt) + "\n"
                        + where + "\n"
                        + "Add your progress update in Compass:\n"
                        + link(siteUrl, "/teams"));
    }

    /** Email version of any in-app notification. */
    public static EmailMessage fromNotification(String message, String siteUrl) {
        return new EmailMessage("Compass notification",
                message + "\n\n"
                        + "Open Compass: " + link(siteUrl, "/notifications") + "\n"
                        + "Change your email settings: " + link(siteUrl, "/settings/notifications"));
    }

    private static String codeLifetime() {
        long hours = Rules.VERIFICATION_CODE_TTL.toHours();
        return hours == 1 ? "1 hour" : hours + " hours";
    }

    private static String link(String siteUrl, String path) {
        return siteUrl.replaceAll("/+$", "") + path;
    }
}
