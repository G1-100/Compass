package edu.usc.compass.notifications.dao;

import edu.usc.compass.common.Rules;
import edu.usc.compass.notifications.model.NotificationModels.EmailStatus;
import edu.usc.compass.notifications.model.NotificationModels.QueuedEmail;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

/** SQL for email_queue. Owner: Raegen. SQLExceptions are rethrown unchecked so the transaction rolls back. */
public class EmailQueueDao {

    public void insert(Connection c, String toEmail, String subject, String body) {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO email_queue (to_email, subject, body_text) VALUES (?, ?, ?)")) {
            ps.setString(1, toEmail);
            ps.setString(2, subject);
            ps.setString(3, body);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw failed(e);
        }
    }

    /**
     * Atomically claim up to {@code limit} due PENDING rows (FOR UPDATE SKIP LOCKED) and mark them SENDING.
     * While SENDING, next_attempt_at is the claim's expiry ({@link Rules#EMAIL_CLAIM_LEASE}): a row still SENDING
     * after that was abandoned by a stopped server and is claimed again. The caller must commit before sending.
     */
    public List<QueuedEmail> claimDue(Connection c, Instant now, int limit) {
        String sql = """
                WITH due AS (
                    SELECT email_id FROM email_queue
                    WHERE status IN ('PENDING', 'SENDING') AND next_attempt_at <= ?
                    ORDER BY next_attempt_at, email_id
                    LIMIT ?
                    FOR UPDATE SKIP LOCKED
                )
                UPDATE email_queue q SET status = 'SENDING', next_attempt_at = ?
                FROM due
                WHERE q.email_id = due.email_id
                RETURNING q.email_id, q.to_email, q.subject, q.body_text, q.status, q.attempts,
                          q.next_attempt_at, q.last_error
                """;
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            setInstant(ps, 1, now);
            ps.setInt(2, limit);
            setInstant(ps, 3, now.plus(Rules.EMAIL_CLAIM_LEASE));
            try (ResultSet rs = ps.executeQuery()) {
                List<QueuedEmail> claimed = new ArrayList<>();
                while (rs.next()) {
                    claimed.add(new QueuedEmail(
                            rs.getLong("email_id"),
                            rs.getString("to_email"),
                            rs.getString("subject"),
                            rs.getString("body_text"),
                            EmailStatus.valueOf(rs.getString("status")),
                            rs.getInt("attempts"),
                            rs.getObject("next_attempt_at", OffsetDateTime.class).toInstant(),
                            rs.getString("last_error")));
                }
                return claimed;
            }
        } catch (SQLException e) {
            throw failed(e);
        }
    }

    public void markSent(Connection c, long emailId, Instant now) {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE email_queue SET status = 'SENT', sent_at = ?, last_error = NULL WHERE email_id = ?")) {
            setInstant(ps, 1, now);
            ps.setLong(2, emailId);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw failed(e);
        }
    }

    /** attempts + 1; status back to PENDING with nextAttemptAt, or FAILED if out of attempts. */
    public void markFailed(Connection c, long emailId, String error, Instant nextAttemptAt, boolean giveUp) {
        String sql = "UPDATE email_queue SET attempts = attempts + 1, status = ?, last_error = ?, "
                + "next_attempt_at = COALESCE(?, next_attempt_at) WHERE email_id = ?";
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, (giveUp ? EmailStatus.FAILED : EmailStatus.PENDING).name());
            ps.setString(2, error);
            setInstant(ps, 3, nextAttemptAt);
            ps.setLong(4, emailId);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw failed(e);
        }
    }

    private static void setInstant(PreparedStatement ps, int index, Instant value) throws SQLException {
        if (value == null) {
            ps.setNull(index, Types.TIMESTAMP_WITH_TIMEZONE);
        } else {
            ps.setObject(index, OffsetDateTime.ofInstant(value, ZoneOffset.UTC));
        }
    }

    private static IllegalStateException failed(SQLException e) {
        return new IllegalStateException("Database error: " + e.getMessage(), e);
    }
}
