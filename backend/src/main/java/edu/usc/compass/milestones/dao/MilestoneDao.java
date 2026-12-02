package edu.usc.compass.milestones.dao;

import edu.usc.compass.milestones.model.MilestoneModels.LinkedTask;
import edu.usc.compass.milestones.model.MilestoneModels.LinkedTaskRow;
import edu.usc.compass.milestones.model.MilestoneModels.Milestone;
import edu.usc.compass.tasks.model.EffortLevel;
import edu.usc.compass.tasks.model.TaskModels.TaskStatus;

import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** SQL for milestones and milestone_tasks. Owner: Siya. */
public class MilestoneDao {

    private static final String SELECT =
            "SELECT milestone_id, project_id, name, description, target_date, created_at, version FROM milestones ";

    public Optional<Milestone> findById(Connection c, long milestoneId) throws SQLException {
        return findOne(c, SELECT + "WHERE milestone_id = ?", milestoneId);
    }

    /** select ... for update, serializes changes to one milestone's linked tasks. */
    public Optional<Milestone> findForUpdate(Connection c, long milestoneId) throws SQLException {
        return findOne(c, SELECT + "WHERE milestone_id = ? FOR UPDATE", milestoneId);
    }

    public List<Milestone> findByProject(Connection c, long projectId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(SELECT + "WHERE project_id = ? ORDER BY target_date, milestone_id")) {
            ps.setLong(1, projectId);
            try (ResultSet rs = ps.executeQuery()) {
                List<Milestone> milestones = new ArrayList<>();
                while (rs.next()) {
                    milestones.add(map(rs));
                }
                return milestones;
            }
        }
    }

    public List<Long> findLinkedTaskIds(Connection c, long milestoneId) throws SQLException {
        String sql = "SELECT task_id FROM milestone_tasks WHERE milestone_id = ? ORDER BY task_id";
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, milestoneId);
            try (ResultSet rs = ps.executeQuery()) {
                List<Long> ids = new ArrayList<>();
                while (rs.next()) {
                    ids.add(rs.getLong(1));
                }
                return ids;
            }
        }
    }

    /** JOIN tasks to get each linked task's effort and status. */
    public List<LinkedTask> findLinkedTasks(Connection c, long milestoneId) throws SQLException {
        String sql = "SELECT t.effort, t.status FROM milestone_tasks mt JOIN tasks t ON t.task_id = mt.task_id "
                + "WHERE mt.milestone_id = ?";
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, milestoneId);
            try (ResultSet rs = ps.executeQuery()) {
                List<LinkedTask> tasks = new ArrayList<>();
                while (rs.next()) {
                    tasks.add(new LinkedTask(EffortLevel.valueOf(rs.getString("effort")),
                            TaskStatus.valueOf(rs.getString("status"))));
                }
                return tasks;
            }
        }
    }

    /** every link of every milestone in a project, in one query (avoids one query pair per milestone). */
    public List<LinkedTaskRow> findLinkedTaskRowsByProject(Connection c, long projectId) throws SQLException {
        String sql = "SELECT mt.milestone_id, mt.task_id, t.effort, t.status FROM milestone_tasks mt "
                + "JOIN milestones m ON m.milestone_id = mt.milestone_id "
                + "JOIN tasks t ON t.task_id = mt.task_id "
                + "WHERE m.project_id = ? ORDER BY mt.milestone_id, mt.task_id";
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, projectId);
            try (ResultSet rs = ps.executeQuery()) {
                List<LinkedTaskRow> rows = new ArrayList<>();
                while (rs.next()) {
                    rows.add(new LinkedTaskRow(rs.getLong("milestone_id"), rs.getLong("task_id"),
                            EffortLevel.valueOf(rs.getString("effort")), TaskStatus.valueOf(rs.getString("status"))));
                }
                return rows;
            }
        }
    }

    /** which of these ids are real tasks of the project (pending or rejected suggestions do not count). */
    public List<Long> findTaskIdsInProject(Connection c, long projectId, List<Long> taskIds) throws SQLException {
        String sql = "SELECT task_id FROM tasks WHERE project_id = ? AND task_id = ANY (?) "
                + "AND (suggestion_status IS NULL OR suggestion_status = 'APPROVED')";
        Array ids = c.createArrayOf("bigint", taskIds.toArray());
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, projectId);
            ps.setArray(2, ids);
            try (ResultSet rs = ps.executeQuery()) {
                List<Long> found = new ArrayList<>();
                while (rs.next()) {
                    found.add(rs.getLong(1));
                }
                return found;
            }
        } finally {
            ids.free();
        }
    }

    public long insert(Connection c, long projectId, String name, String description, LocalDate targetDate)
            throws SQLException {
        String sql = "INSERT INTO milestones (project_id, name, description, target_date) VALUES (?, ?, ?, ?) "
                + "RETURNING milestone_id";
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, projectId);
            ps.setString(2, name);
            ps.setString(3, description);
            ps.setObject(4, targetDate);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    /** Changing the milestone date must NOT change any task's due date. */
    public boolean update(Connection c, long milestoneId, String name, String description, LocalDate targetDate,
                          int expectedVersion) throws SQLException {
        String sql = "UPDATE milestones SET name = ?, description = ?, target_date = ?, version = version + 1 "
                + "WHERE milestone_id = ? AND version = ?";
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, name);
            ps.setString(2, description);
            ps.setObject(3, targetDate);
            ps.setLong(4, milestoneId);
            ps.setInt(5, expectedVersion);
            return ps.executeUpdate() == 1;
        }
    }

    /** adds links without touching the milestone version (used when a milestone is first created). */
    public void linkTasks(Connection c, long milestoneId, List<Long> taskIds) throws SQLException {
        if (taskIds.isEmpty()) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO milestone_tasks (milestone_id, task_id) VALUES (?, ?)")) {
            for (Long taskId : taskIds) {
                ps.setLong(1, milestoneId);
                ps.setLong(2, taskId);
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    /** Delete + insert milestone_tasks rows and bump the milestone version. */
    public void replaceLinkedTasks(Connection c, long milestoneId, List<Long> taskIds) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM milestone_tasks WHERE milestone_id = ?")) {
            ps.setLong(1, milestoneId);
            ps.executeUpdate();
        }
        linkTasks(c, milestoneId, taskIds);
        try (PreparedStatement ps = c.prepareStatement("UPDATE milestones SET version = version + 1 WHERE milestone_id = ?")) {
            ps.setLong(1, milestoneId);
            ps.executeUpdate();
        }
    }

    /** Linked tasks are kept (only milestone_tasks rows cascade). */
    public void delete(Connection c, long milestoneId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM milestones WHERE milestone_id = ?")) {
            ps.setLong(1, milestoneId);
            ps.executeUpdate();
        }
    }

    private Optional<Milestone> findOne(Connection c, String sql, long milestoneId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, milestoneId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(map(rs)) : Optional.empty();
            }
        }
    }

    private static Milestone map(ResultSet rs) throws SQLException {
        return new Milestone(
                rs.getLong("milestone_id"),
                rs.getLong("project_id"),
                rs.getString("name"),
                rs.getString("description"),
                rs.getObject("target_date", LocalDate.class),
                rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                rs.getInt("version"));
    }
}
