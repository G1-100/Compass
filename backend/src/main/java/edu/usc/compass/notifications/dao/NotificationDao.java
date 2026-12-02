package edu.usc.compass.notifications.dao;

import edu.usc.compass.common.PageRequest;
import edu.usc.compass.notifications.NotificationDtos.NotificationFilter;
import edu.usc.compass.notifications.model.NotificationModels.Notification;
import edu.usc.compass.notifications.model.NotificationModels.NotificationPreference;
import edu.usc.compass.notifications.model.NotificationModels.NotificationType;

import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * SQL for notifications and notification_preferences. Owner: Raegen.
 * SQLExceptions are rethrown unchecked because NotificationService.notify (a shared contract) declares none;
 * Database.inTransaction still rolls back on them.
 */
public class NotificationDao {

    private static final String COLUMNS =
            "notif_id, user_id, notif_type, project_id, task_id, message, is_read, read_at, email_sent_at, created_at";

    /** What notify needs to know about one recipient. A user with no preferences row has both channels on. */
    public record Recipient(long userId, String email, boolean emailEnabled, boolean inAppEnabled) {
    }

    public long insert(Connection c, long userId, NotificationType type, Long projectId, Long taskId, String message) {
        String sql = "INSERT INTO notifications (user_id, notif_type, project_id, task_id, message) "
                + "VALUES (?, ?, ?, ?, ?) RETURNING notif_id";
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, userId);
            ps.setString(2, type.name());
            ps.setObject(3, projectId, Types.BIGINT);
            ps.setObject(4, taskId, Types.BIGINT);
            ps.setString(5, message);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        } catch (SQLException e) {
            throw failed(e);
        }
    }

    /** Newest first. */
    public List<Notification> findForUser(Connection c, long userId, NotificationFilter filter, PageRequest page) {
        List<Object> params = new ArrayList<>();
        String sql = "SELECT " + COLUMNS + " FROM notifications" + where(userId, filter, params)
                + " ORDER BY created_at DESC, notif_id DESC LIMIT ? OFFSET ?";
        params.add(page.limit());
        params.add(page.offset());
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            bind(ps, params);
            try (ResultSet rs = ps.executeQuery()) {
                List<Notification> found = new ArrayList<>();
                while (rs.next()) {
                    found.add(map(rs));
                }
                return found;
            }
        } catch (SQLException e) {
            throw failed(e);
        }
    }

    public long countForUser(Connection c, long userId, NotificationFilter filter) {
        List<Object> params = new ArrayList<>();
        String sql = "SELECT count(*) FROM notifications" + where(userId, filter, params);
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            bind(ps, params);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        } catch (SQLException e) {
            throw failed(e);
        }
    }

    public long countUnread(Connection c, long userId) {
        return countForUser(c, userId, new NotificationFilter(false, null, null));
    }

    /** UPDATE ... WHERE notif_id = ? AND user_id = ?; false if not the user's notification. */
    public boolean setRead(Connection c, long notifId, long userId, boolean isRead) {
        // read_at keeps the first time it was read; marking unread clears it.
        String sql = "UPDATE notifications SET is_read = ?, "
                + "read_at = CASE WHEN ? THEN COALESCE(read_at, now()) END "
                + "WHERE notif_id = ? AND user_id = ?";
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setBoolean(1, isRead);
            ps.setBoolean(2, isRead);
            ps.setLong(3, notifId);
            ps.setLong(4, userId);
            return ps.executeUpdate() == 1;
        } catch (SQLException e) {
            throw failed(e);
        }
    }

    public Optional<Notification> findById(Connection c, long notifId, long userId) {
        String sql = "SELECT " + COLUMNS + " FROM notifications WHERE notif_id = ? AND user_id = ?";
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, notifId);
            ps.setLong(2, userId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(map(rs)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw failed(e);
        }
    }

    public Optional<NotificationPreference> findPreferences(Connection c, long userId) {
        String sql = "SELECT email_enabled, in_app_enabled, EXTRACT(EPOCH FROM early_notif_time)::bigint AS early_seconds "
                + "FROM notification_preferences WHERE user_id = ?";
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                long seconds = rs.getLong("early_seconds");
                Duration early = rs.wasNull() ? null : Duration.ofSeconds(seconds);
                return Optional.of(new NotificationPreference(userId, rs.getBoolean("email_enabled"),
                        rs.getBoolean("in_app_enabled"), early));
            }
        } catch (SQLException e) {
            throw failed(e);
        }
    }

    public void upsertPreferences(Connection c, NotificationPreference prefs) {
        String sql = "INSERT INTO notification_preferences (user_id, email_enabled, in_app_enabled, early_notif_time) "
                + "VALUES (?, ?, ?, ?::bigint * INTERVAL '1 second') "
                + "ON CONFLICT (user_id) DO UPDATE SET email_enabled = EXCLUDED.email_enabled, "
                + "in_app_enabled = EXCLUDED.in_app_enabled, early_notif_time = EXCLUDED.early_notif_time";
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, prefs.userId());
            ps.setBoolean(2, prefs.emailEnabled());
            ps.setBoolean(3, prefs.inAppEnabled());
            ps.setObject(4, prefs.earlyNotifTime() == null ? null : prefs.earlyNotifTime().toSeconds(), Types.BIGINT);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw failed(e);
        }
    }

    /** Email address and channel settings for each user id that exists, in one query. */
    public List<Recipient> findRecipients(Connection c, List<Long> userIds) {
        String sql = "SELECT u.user_id, u.email, COALESCE(p.email_enabled, TRUE), COALESCE(p.in_app_enabled, TRUE) "
                + "FROM users u LEFT JOIN notification_preferences p ON p.user_id = u.user_id "
                + "WHERE u.user_id = ANY (?) ORDER BY u.user_id";
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            Array ids = c.createArrayOf("bigint", userIds.toArray());
            ps.setArray(1, ids);
            try (ResultSet rs = ps.executeQuery()) {
                List<Recipient> recipients = new ArrayList<>();
                while (rs.next()) {
                    recipients.add(new Recipient(rs.getLong(1), rs.getString(2), rs.getBoolean(3), rs.getBoolean(4)));
                }
                return recipients;
            }
        } catch (SQLException e) {
            throw failed(e);
        }
    }

    /** Every member of a team (read-only query on team_memberships, for custom notifications). */
    public List<Long> findTeamMemberIds(Connection c, long teamId) {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT user_id FROM team_memberships WHERE team_id = ? ORDER BY user_id")) {
            ps.setLong(1, teamId);
            try (ResultSet rs = ps.executeQuery()) {
                List<Long> ids = new ArrayList<>();
                while (rs.next()) {
                    ids.add(rs.getLong(1));
                }
                return ids;
            }
        } catch (SQLException e) {
            throw failed(e);
        }
    }

    // ---- helpers ----------------------------------------------------------

    /** Always scoped to one user; the optional filters are appended. */
    private static String where(long userId, NotificationFilter filter, List<Object> params) {
        StringBuilder sql = new StringBuilder(" WHERE user_id = ?");
        params.add(userId);
        if (filter.read() != null) {
            sql.append(" AND is_read = ?");
            params.add(filter.read());
        }
        if (filter.projectId() != null) {
            sql.append(" AND project_id = ?");
            params.add(filter.projectId());
        }
        if (filter.taskId() != null) {
            sql.append(" AND task_id = ?");
            params.add(filter.taskId());
        }
        return sql.toString();
    }

    private static void bind(PreparedStatement ps, List<Object> params) throws SQLException {
        for (int i = 0; i < params.size(); i++) {
            ps.setObject(i + 1, params.get(i));
        }
    }

    private static Notification map(ResultSet rs) throws SQLException {
        return new Notification(
                rs.getLong("notif_id"),
                rs.getLong("user_id"),
                NotificationType.valueOf(rs.getString("notif_type")),
                rs.getObject("project_id", Long.class),
                rs.getObject("task_id", Long.class),
                rs.getString("message"),
                rs.getBoolean("is_read"),
                instant(rs, "read_at"),
                instant(rs, "email_sent_at"),
                instant(rs, "created_at"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static IllegalStateException failed(SQLException e) {
        return new IllegalStateException("Database error: " + e.getMessage(), e);
    }
}
