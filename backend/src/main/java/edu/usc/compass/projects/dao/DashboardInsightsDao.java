package edu.usc.compass.projects.dao;

import edu.usc.compass.projects.model.ProjectModels.ActivityItem;
import edu.usc.compass.projects.model.ProjectModels.ActivityWeek;
import edu.usc.compass.projects.model.ProjectModels.CheckinStatus;

import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Read-only queries behind the dashboard's check-in, alert, notification and activity panels. */
public class DashboardInsightsDao {

    private static final String CHECKIN_COLUMNS = """
            SELECT c.checkin_id, c.scheduled_at, c.status, c.location,
                   (SELECT COUNT(*) FROM checkin_updates cu
                     JOIN team_memberships tm ON tm.team_id = c.team_id AND tm.user_id = cu.user_id
                     WHERE cu.checkin_id = c.checkin_id) AS submitted,
                   (SELECT COUNT(*) FROM team_memberships tm WHERE tm.team_id = c.team_id) AS members,
                   EXISTS (SELECT 1 FROM checkin_updates cu WHERE cu.checkin_id = c.checkin_id AND cu.user_id = ?) AS mine
            FROM checkins c
            """;

    /** The soonest SCHEDULED check-in at or after {@code now}. */
    public Optional<CheckinStatus> findNextCheckin(Connection c, long teamId, long userId, Instant now) throws SQLException {
        return oneCheckin(c, CHECKIN_COLUMNS + """
                WHERE c.team_id = ? AND c.status = 'SCHEDULED' AND c.scheduled_at >= ?
                ORDER BY c.scheduled_at, c.checkin_id LIMIT 1
                """, userId, teamId, now);
    }

    /** The latest check-in that was completed or whose time has passed (canceled ones are skipped). */
    public Optional<CheckinStatus> findLastCheckin(Connection c, long teamId, long userId, Instant now) throws SQLException {
        return oneCheckin(c, CHECKIN_COLUMNS + """
                WHERE c.team_id = ? AND c.status <> 'CANCELED' AND (c.status = 'COMPLETED' OR c.scheduled_at < ?)
                ORDER BY c.scheduled_at DESC, c.checkin_id DESC LIMIT 1
                """, userId, teamId, now);
    }

    public long countUnreadNotifications(Connection c, long projectId, long userId) throws SQLException {
        return count(c, "SELECT COUNT(*) FROM notifications WHERE project_id = ? AND user_id = ? AND NOT is_read",
                projectId, userId);
    }

    public long countOpenAlerts(Connection c, long projectId) throws SQLException {
        return count(c, "SELECT COUNT(*) FROM workload_alerts WHERE project_id = ? AND status = 'OPEN'", projectId);
    }

    /**
     * Activity entries per week (weeks start Monday) for the {@code weeks} weeks ending with the week of
     * {@code today}, oldest first, including weeks with no activity. Sprint-level entries count too.
     */
    public List<ActivityWeek> activityByWeek(Connection c, long projectId, LocalDate today, int weeks) throws SQLException {
        String sql = """
                WITH series AS (
                    SELECT generate_series(date_trunc('week', ?::date) - (? - 1) * INTERVAL '1 week',
                                           date_trunc('week', ?::date), INTERVAL '1 week')::date AS week_start
                ), entries AS (
                    SELECT date_trunc('week', a.created_at AT TIME ZONE 'UTC')::date AS week_start
                    FROM task_activity a
                    LEFT JOIN tasks t ON t.task_id = a.task_id
                    LEFT JOIN sprints s ON s.sprint_id = a.sprint_id
                    WHERE COALESCE(t.project_id, s.project_id) = ?
                      AND a.created_at >= date_trunc('week', ?::date) - (? - 1) * INTERVAL '1 week'
                )
                SELECT s.week_start, COUNT(e.week_start) AS entries
                FROM series s LEFT JOIN entries e ON e.week_start = s.week_start
                GROUP BY s.week_start ORDER BY s.week_start
                """;
        List<ActivityWeek> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setDate(1, Date.valueOf(today));
            ps.setInt(2, weeks);
            ps.setDate(3, Date.valueOf(today));
            ps.setLong(4, projectId);
            ps.setDate(5, Date.valueOf(today));
            ps.setInt(6, weeks);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new ActivityWeek(rs.getDate(1).toLocalDate(), rs.getLong(2)));
                }
            }
        }
        return out;
    }

    /** The newest activity entries in the project, newest first. */
    public List<ActivityItem> recentActivity(Connection c, long projectId, int limit) throws SQLException {
        String sql = """
                SELECT a.activity_id, a.created_at, u.display_name, a.activity_type, a.task_id, t.title,
                       a.old_value, a.new_value
                FROM task_activity a
                LEFT JOIN tasks t ON t.task_id = a.task_id
                LEFT JOIN sprints s ON s.sprint_id = a.sprint_id
                LEFT JOIN users u ON u.user_id = a.actor_user_id
                WHERE COALESCE(t.project_id, s.project_id) = ?
                ORDER BY a.created_at DESC, a.activity_id DESC
                LIMIT ?
                """;
        List<ActivityItem> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, projectId);
            ps.setInt(2, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long taskId = rs.getLong(5);
                    out.add(new ActivityItem(rs.getLong(1), rs.getTimestamp(2).toInstant(), rs.getString(3),
                            rs.getString(4), rs.wasNull() ? null : taskId, rs.getString(6), rs.getString(7),
                            rs.getString(8)));
                }
            }
        }
        return out;
    }

    private static Optional<CheckinStatus> oneCheckin(Connection c, String sql, long userId, long teamId, Instant now)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, userId);
            ps.setLong(2, teamId);
            ps.setTimestamp(3, Timestamp.from(now));
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return Optional.empty();
                return Optional.of(new CheckinStatus(rs.getLong(1), rs.getTimestamp(2).toInstant(), rs.getString(3),
                        rs.getString(4), rs.getInt(5), rs.getInt(6), rs.getBoolean(7)));
            }
        }
    }

    private static long count(Connection c, String sql, long... params) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) ps.setLong(i + 1, params[i]);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0;
            }
        }
    }
}
