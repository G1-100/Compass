package edu.usc.compass.notifications.dao;

import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Claims deadline reminders (table deadline_reminders). Each claim is an INSERT ... ON CONFLICT DO NOTHING
 * RETURNING, so overlapping job runs never send the same reminder twice.
 */
public class DeadlineReminderDao {

    /** One claimed reminder target and the users who should hear about it. */
    public record Claim(long targetId, long projectId, String name, LocalDate dueDate, List<Long> userIds) {
    }

    private static final String BOARD_TASK = "(t.suggestion_status IS NULL OR t.suggestion_status = 'APPROVED')";
    private static final String POINTS = "CASE t.effort WHEN 'MINOR' THEN 1 WHEN 'MODERATE' THEN 3 "
            + "WHEN 'HIGH' THEN 5 WHEN 'EXTREME' THEN 8 END";

    /** Incomplete board tasks due between {@code from} and {@code to}, claimed per assignee. */
    public List<Claim> claimTasksDueSoon(Connection c, LocalDate from, LocalDate to) throws SQLException {
        String sql = """
                WITH claimed AS (
                    INSERT INTO deadline_reminders (kind, target_id, user_id, due_date)
                    SELECT 'TASK_DUE_SOON', t.task_id, ta.user_id, t.due_date
                    FROM tasks t
                    JOIN task_assignees ta ON ta.task_id = t.task_id
                    JOIN projects p ON p.project_id = t.project_id
                    WHERE t.status <> 'DONE' AND %s AND p.archived_at IS NULL
                      AND t.due_date BETWEEN ? AND ?
                    ON CONFLICT DO NOTHING
                    RETURNING target_id, user_id
                )
                SELECT t.task_id, t.project_id, t.title, t.due_date, cl.user_id
                FROM claimed cl JOIN tasks t ON t.task_id = cl.target_id
                ORDER BY t.task_id, cl.user_id
                """.formatted(BOARD_TASK);
        return claim(c, sql, from, to);
    }

    /** Open projects whose target date is between {@code from} and {@code to}, claimed per team member. */
    public List<Claim> claimProjectDeadlines(Connection c, LocalDate from, LocalDate to) throws SQLException {
        String sql = """
                WITH claimed AS (
                    INSERT INTO deadline_reminders (kind, target_id, user_id, due_date)
                    SELECT 'PROJECT_DEADLINE', p.project_id, tm.user_id, p.target_date
                    FROM projects p
                    JOIN team_memberships tm ON tm.team_id = p.team_id
                    WHERE p.archived_at IS NULL AND p.status <> 'COMPLETED'
                      AND p.target_date BETWEEN ? AND ?
                    ON CONFLICT DO NOTHING
                    RETURNING target_id, user_id
                )
                SELECT p.project_id, p.project_id, p.name, p.target_date, cl.user_id
                FROM claimed cl JOIN projects p ON p.project_id = cl.target_id
                ORDER BY p.project_id, cl.user_id
                """;
        return claim(c, sql, from, to);
    }

    /**
     * Open projects whose target date is on or before {@code horizon} and whose effort-weighted progress is
     * below {@code minPercent}; claimed per team lead. A project with no tasks counts as 0% done.
     */
    public List<Claim> claimProjectsBehindSchedule(Connection c, LocalDate horizon, double minPercent)
            throws SQLException {
        String sql = """
                WITH behind AS (
                    SELECT p.project_id, p.team_id, p.target_date
                    FROM projects p
                    LEFT JOIN tasks t ON t.project_id = p.project_id AND %s
                    WHERE p.archived_at IS NULL AND p.status <> 'COMPLETED'
                      AND p.target_date IS NOT NULL AND p.target_date <= ?
                    GROUP BY p.project_id, p.team_id, p.target_date
                    HAVING COALESCE(100.0 * SUM(%s) FILTER (WHERE t.status = 'DONE')
                                    / NULLIF(SUM(%s), 0), 0) < ?
                ), claimed AS (
                    INSERT INTO deadline_reminders (kind, target_id, user_id, due_date)
                    SELECT 'PROJECT_BEHIND_SCHEDULE', b.project_id, tm.user_id, b.target_date
                    FROM behind b
                    JOIN team_memberships tm ON tm.team_id = b.team_id AND tm.role = 'LEAD'
                    ON CONFLICT DO NOTHING
                    RETURNING target_id, user_id
                )
                SELECT p.project_id, p.project_id, p.name, p.target_date, cl.user_id
                FROM claimed cl JOIN projects p ON p.project_id = cl.target_id
                ORDER BY p.project_id, cl.user_id
                """.formatted(BOARD_TASK, POINTS, POINTS);
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setDate(1, Date.valueOf(horizon));
            ps.setDouble(2, minPercent);
            return group(ps);
        }
    }

    private static List<Claim> claim(Connection c, String sql, LocalDate from, LocalDate to) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setDate(1, Date.valueOf(from));
            ps.setDate(2, Date.valueOf(to));
            return group(ps);
        }
    }

    private static List<Claim> group(PreparedStatement ps) throws SQLException {
        Map<Long, Claim> byTarget = new LinkedHashMap<>();
        try (ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                long targetId = rs.getLong(1);
                long userId = rs.getLong(5);
                Claim claim = byTarget.computeIfAbsent(targetId, id -> {
                    try {
                        return new Claim(id, rs.getLong(2), rs.getString(3), rs.getDate(4).toLocalDate(),
                                new ArrayList<>());
                    } catch (SQLException e) {
                        throw new IllegalStateException(e);
                    }
                });
                claim.userIds().add(userId);
            }
        }
        return List.copyOf(byTarget.values());
    }
}
