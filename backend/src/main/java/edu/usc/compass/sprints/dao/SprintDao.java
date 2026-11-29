package edu.usc.compass.sprints.dao;

import edu.usc.compass.sprints.model.SprintModels.Sprint;
import edu.usc.compass.sprints.model.SprintModels.SprintStatus;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** SQL for sprints. Owner: Siya. */
public class SprintDao {

    private static final String SELECT =
            "SELECT sprint_id, project_id, name, start_date, end_date, status, completed_at, version FROM sprints ";

    public Optional<Sprint> findById(Connection c, long sprintId) throws SQLException {
        return findOne(c, SELECT + "WHERE sprint_id = ?", sprintId);
    }

    /** select ... for update, the first step of CompleteSprint so two completions run one at a time. */
    public Optional<Sprint> findForUpdate(Connection c, long sprintId) throws SQLException {
        return findOne(c, SELECT + "WHERE sprint_id = ? FOR UPDATE", sprintId);
    }

    public List<Sprint> findByProject(Connection c, long projectId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(SELECT + "WHERE project_id = ? ORDER BY start_date, sprint_id")) {
            ps.setLong(1, projectId);
            try (ResultSet rs = ps.executeQuery()) {
                List<Sprint> sprints = new ArrayList<>();
                while (rs.next()) {
                    sprints.add(map(rs));
                }
                return sprints;
            }
        }
    }

    public long insert(Connection c, long projectId, String name, LocalDate start, LocalDate end) throws SQLException {
        String sql = "INSERT INTO sprints (project_id, name, start_date, end_date) VALUES (?, ?, ?, ?) RETURNING sprint_id";
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, projectId);
            ps.setString(2, name);
            ps.setObject(3, start);
            ps.setObject(4, end);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    /** version-checked update, returns false when the version no longer matches. */
    public boolean update(Connection c, long sprintId, String name, LocalDate start, LocalDate end, int expectedVersion)
            throws SQLException {
        String sql = "UPDATE sprints SET name = ?, start_date = ?, end_date = ?, version = version + 1 "
                + "WHERE sprint_id = ? AND version = ?";
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, name);
            ps.setObject(2, start);
            ps.setObject(3, end);
            ps.setLong(4, sprintId);
            ps.setInt(5, expectedVersion);
            return ps.executeUpdate() == 1;
        }
    }

    /** Sets status (and completed_at when COMPLETED) and version = newVersion. */
    public void updateStatus(Connection c, long sprintId, SprintStatus status, int newVersion) throws SQLException {
        String sql = status == SprintStatus.COMPLETED
                ? "UPDATE sprints SET status = ?, completed_at = now(), version = ? WHERE sprint_id = ?"
                : "UPDATE sprints SET status = ?, version = ? WHERE sprint_id = ?";
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, status.name());
            ps.setInt(2, newVersion);
            ps.setLong(3, sprintId);
            ps.executeUpdate();
        }
    }

    public void delete(Connection c, long sprintId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM sprints WHERE sprint_id = ?")) {
            ps.setLong(1, sprintId);
            ps.executeUpdate();
        }
    }

    private Optional<Sprint> findOne(Connection c, String sql, long sprintId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, sprintId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(map(rs)) : Optional.empty();
            }
        }
    }

    private static Sprint map(ResultSet rs) throws SQLException {
        OffsetDateTime completedAt = rs.getObject("completed_at", OffsetDateTime.class);
        return new Sprint(
                rs.getLong("sprint_id"),
                rs.getLong("project_id"),
                rs.getString("name"),
                rs.getObject("start_date", LocalDate.class),
                rs.getObject("end_date", LocalDate.class),
                SprintStatus.valueOf(rs.getString("status")),
                completedAt == null ? null : completedAt.toInstant(),
                rs.getInt("version"));
    }
}
