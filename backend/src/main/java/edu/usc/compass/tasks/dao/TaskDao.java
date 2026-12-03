package edu.usc.compass.tasks.dao;

import edu.usc.compass.common.ApiException;
import edu.usc.compass.common.PageRequest;
import edu.usc.compass.tasks.TaskDtos.AssigneeInput;
import edu.usc.compass.tasks.TaskDtos.TaskFilter;
import edu.usc.compass.tasks.TaskDtos.TaskSort;
import edu.usc.compass.tasks.model.EffortLevel;
import edu.usc.compass.tasks.model.TaskModels.Assignee;
import edu.usc.compass.tasks.model.TaskModels.AssignmentRow;
import edu.usc.compass.tasks.model.TaskModels.SuggestionStatus;
import edu.usc.compass.tasks.model.TaskModels.Task;
import edu.usc.compass.tasks.model.TaskModels.TaskStatus;
import edu.usc.compass.workload.model.WorkloadModels.LateRiskStatus;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * SQL for tasks and task_assignees. Owner: Adam.
 * Methods marked SHARED are called by other features (sprints, milestones, workload, dashboard, guest view);
 * keep their signatures stable.
 *
 * <p>Tasks come back with their assignees, {@code overdue} computed against the database's CURRENT_DATE, and
 * {@code lateRisk = UNKNOWN}. TaskService recomputes both with its injected clock before returning them.
 */
public class TaskDao {

    /** A pending or rejected suggestion is not a task yet: it never shows on the board or counts as work. */
    private static final String IS_BOARD_TASK =
            "(t.suggestion_status IS NULL OR t.suggestion_status = 'APPROVED')";

    private static final String SELECT_TASK = """
            SELECT t.task_id, t.project_id, t.sprint_id, t.title, t.description, t.due_date, t.effort, t.status,
                   t.suggestion_status, t.suggested_by, t.created_by, t.created_at, t.updated_at, t.version,
                   (t.status <> 'DONE' AND t.due_date IS NOT NULL AND t.due_date < CURRENT_DATE) AS overdue
            FROM tasks t
            """;

    private static final String EFFORT_POINTS_SQL =
            "CASE t.effort WHEN 'MINOR' THEN 1 WHEN 'MODERATE' THEN 3 WHEN 'HIGH' THEN 5 ELSE 8 END";

    /** A sprint as far as task validation needs to know it. */
    public record SprintRef(long sprintId, long projectId, String name, String status) {
        public boolean isCompleted() {
            return "COMPLETED".equals(status);
        }
    }

    /** SHARED — already implemented. The project a task belongs to, or 404. */
    public long findProjectId(Connection c, long taskId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT project_id FROM tasks WHERE task_id = ?")) {
            ps.setLong(1, taskId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw ApiException.notFound();
                }
                return rs.getLong(1);
            }
        }
    }

    /** One task with its assignees. overdue/lateRisk may be filled in by the service. */
    public Optional<Task> findById(Connection c, long taskId) {
        return first(c, SELECT_TASK + "WHERE t.task_id = ?", List.of(taskId));
    }

    /** Same as findById but SELECT ... FOR UPDATE. */
    public Optional<Task> findForUpdate(Connection c, long taskId) {
        return first(c, SELECT_TASK + "WHERE t.task_id = ? FOR UPDATE OF t", List.of(taskId));
    }

    /**
     * SHARED (dashboard). All board tasks for one project, with assignees.
     * Excludes pending and rejected suggestions. No pagination.
     */
    public List<Task> findAllForProject(Connection c, long projectId) {
        String sql = SELECT_TASK + """
                WHERE t.project_id = ?
                  AND %s
                ORDER BY t.task_id
                """.formatted(IS_BOARD_TASK);
    
        return withAssignees(c, sql, List.of(projectId));
    }
    
    /** Task board query with filters, sorting and paging. Excludes PENDING/REJECTED suggestions. */
    public List<Task> findByProject(Connection c, long projectId, TaskFilter filter, PageRequest page) {
        List<Object> params = new ArrayList<>();
        StringBuilder sql = new StringBuilder(SELECT_TASK)
                .append("LEFT JOIN sprints s ON s.sprint_id = t.sprint_id\n")
                .append("WHERE t.project_id = ? AND ").append(IS_BOARD_TASK);
        params.add(projectId);
        appendFilter(sql, params, filter);
        appendOrderAndPage(sql, params, filter, page);
        return withAssignees(c, sql.toString(), params);
    }

    public long countByProject(Connection c, long projectId, TaskFilter filter) {
        List<Object> params = new ArrayList<>();
        StringBuilder sql = new StringBuilder("SELECT count(*) FROM tasks t WHERE t.project_id = ? AND ")
                .append(IS_BOARD_TASK);
        params.add(projectId);
        appendFilter(sql, params, filter);
        return Sql.count(c, sql.toString(), params);
    }

    /** The user's assigned tasks across all their teams (only teams they still belong to, unarchived projects). */
    public List<Task> findAssignedToUser(Connection c, long userId, TaskFilter filter, PageRequest page) {
        List<Object> params = new ArrayList<>();
        StringBuilder sql = new StringBuilder(SELECT_TASK)
                .append("LEFT JOIN sprints s ON s.sprint_id = t.sprint_id\n");
        appendMine(sql, params, userId);
        appendFilter(sql, params, filter);
        appendOrderAndPage(sql, params, filter, page);
        return withAssignees(c, sql.toString(), params);
    }

    public long countAssignedToUser(Connection c, long userId, TaskFilter filter) {
        List<Object> params = new ArrayList<>();
        StringBuilder sql = new StringBuilder("SELECT count(*) FROM tasks t\n");
        appendMine(sql, params, userId);
        appendFilter(sql, params, filter);
        return Sql.count(c, sql.toString(), params);
    }

    /** PENDING suggestions in a project, newest first. suggestedBy null = everyone's. */
    public List<Task> findPendingSuggestions(Connection c, long projectId, Long suggestedBy, PageRequest page) {
        List<Object> params = new ArrayList<>(List.of(projectId));
        StringBuilder sql = new StringBuilder(SELECT_TASK)
                .append("WHERE t.project_id = ? AND t.suggestion_status = 'PENDING'");
        if (suggestedBy != null) {
            sql.append(" AND t.suggested_by = ?");
            params.add(suggestedBy);
        }
        sql.append(" ORDER BY t.created_at DESC, t.task_id DESC LIMIT ? OFFSET ?");
        params.add(page.limit());
        params.add(page.offset());
        return withAssignees(c, sql.toString(), params);
    }

    public long countPendingSuggestions(Connection c, long projectId, Long suggestedBy) {
        List<Object> params = new ArrayList<>(List.of(projectId));
        String sql = "SELECT count(*) FROM tasks t WHERE t.project_id = ? AND t.suggestion_status = 'PENDING'";
        if (suggestedBy != null) {
            sql += " AND t.suggested_by = ?";
            params.add(suggestedBy);
        }
        return Sql.count(c, sql, params);
    }

    /** SHARED (milestones, guest view). Tasks by id, in any order. */
    public List<Task> findByIds(Connection c, List<Long> taskIds) {
        if (taskIds == null || taskIds.isEmpty()) {
            return List.of();
        }
        return withAssignees(c, SELECT_TASK + "WHERE t.task_id = ANY(?) ORDER BY t.task_id",
                List.of(Sql.longArray(c, taskIds)));
    }

    /** SHARED (sprints). All tasks currently in a sprint. */
    public List<Task> findBySprint(Connection c, long sprintId) {
        return withAssignees(c, SELECT_TASK + "WHERE t.sprint_id = ? AND " + IS_BOARD_TASK + " ORDER BY t.task_id",
                List.of(sprintId));
    }

    /** SHARED (workload, dashboard). Every assignment of a not-Done, non-suggestion task in the project. */
    public List<AssignmentRow> findActiveAssignments(Connection c, long projectId) {
        String sql = """
                SELECT a.task_id, a.user_id, t.effort, t.status, t.due_date, a.allocation_percent,
                       count(*) OVER (PARTITION BY a.task_id) AS assignee_count
                FROM task_assignees a
                JOIN tasks t ON t.task_id = a.task_id
                WHERE t.project_id = ? AND t.status <> 'DONE' AND %s
                ORDER BY a.task_id, a.user_id
                """.formatted(IS_BOARD_TASK);
        return Sql.list(c, sql, List.of(projectId), rs -> new AssignmentRow(
                rs.getLong("task_id"),
                rs.getLong("user_id"),
                EffortLevel.valueOf(rs.getString("effort")),
                TaskStatus.valueOf(rs.getString("status")),
                Sql.date(rs, "due_date"),
                rs.getBigDecimal("allocation_percent"),
                rs.getInt("assignee_count")));
    }

    /** SHARED (drift). Incomplete tasks assigned to the user with dueDate on or before the given date. */
    public List<Task> findIncompleteAssigned(Connection c, long projectId, long userId, LocalDate dueOnOrBefore) {
        String sql = SELECT_TASK + """
                WHERE t.project_id = ? AND t.status <> 'DONE' AND %s
                  AND t.due_date IS NOT NULL AND t.due_date <= ?
                  AND EXISTS (SELECT 1 FROM task_assignees a WHERE a.task_id = t.task_id AND a.user_id = ?)
                ORDER BY t.due_date, t.task_id
                """.formatted(IS_BOARD_TASK);
        return withAssignees(c, sql, List.of(projectId, dueOnOrBefore, userId));
    }

    /** SHARED (drift). Latest time the user changed a task status in this project (from task_activity). */
    public Optional<Instant> findLastStatusChangeBy(Connection c, long projectId, long userId) {
        String sql = """
                SELECT max(a.created_at) AS last_change
                FROM task_activity a
                JOIN tasks t ON t.task_id = a.task_id
                WHERE t.project_id = ? AND a.actor_user_id = ? AND a.activity_type = 'STATUS_CHANGED'
                """;
        return Sql.one(c, sql, List.of(projectId, userId), rs -> Sql.instant(rs, "last_change"));
    }

    /** INSERT a task; suggestionStatus/suggestedBy null for normal tasks. Returns task_id. */
    public long insert(Connection c, long projectId, Long sprintId, String title, String description, LocalDate dueDate,
                       EffortLevel effort, SuggestionStatus suggestionStatus, Long suggestedBy, long createdBy) {
        String sql = """
                INSERT INTO tasks (project_id, sprint_id, title, description, due_date, effort,
                                   suggestion_status, suggested_by, created_by)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                RETURNING task_id
                """;
        return Sql.insertReturningId(c, sql, params(projectId, sprintId, title, description, dueDate, effort,
                suggestionStatus, suggestedBy, createdBy));
    }

    /** Version-checked full update of editable fields; bumps version and updated_at. False on mismatch. */
    public boolean update(Connection c, Task updated, int expectedVersion) {
        String sql = """
                UPDATE tasks
                SET sprint_id = ?, title = ?, description = ?, due_date = ?, effort = ?,
                    updated_at = now(), version = version + 1
                WHERE task_id = ? AND version = ?
                """;
        return Sql.update(c, sql, params(updated.sprintId(), updated.title(), updated.description(),
                updated.dueDate(), updated.effort(), updated.taskId(), expectedVersion)) == 1;
    }

    /** Version-checked; bumps version and updated_at. False on mismatch. */
    public boolean updateStatus(Connection c, long taskId, TaskStatus status, int expectedVersion) {
        return Sql.update(c, """
                UPDATE tasks SET status = ?, updated_at = now(), version = version + 1
                WHERE task_id = ? AND version = ?
                """, List.of(status, taskId, expectedVersion)) == 1;
    }

    /** Sets the suggestion state only (the version is bumped by the edit that goes with it, if any). */
    public void setSuggestionStatus(Connection c, long taskId, SuggestionStatus status) {
        Sql.update(c, "UPDATE tasks SET suggestion_status = ?, updated_at = now() WHERE task_id = ?",
                List.of(status, taskId));
    }

    /** Bumps version and updated_at for a change stored in another table (assignees). False on mismatch. */
    public boolean bumpVersion(Connection c, long taskId, int expectedVersion) {
        return Sql.update(c, """
                UPDATE tasks SET updated_at = now(), version = version + 1
                WHERE task_id = ? AND version = ?
                """, List.of(taskId, expectedVersion)) == 1;
    }

    /** Deletes all task_assignees rows for the task and inserts the new list. */
    public void replaceAssignees(Connection c, long taskId, List<AssigneeInput> assignees) {
        Sql.update(c, "DELETE FROM task_assignees WHERE task_id = ?", List.of(taskId));
        if (assignees == null || assignees.isEmpty()) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO task_assignees (task_id, user_id, allocation_percent) VALUES (?, ?, ?)")) {
            for (AssigneeInput assignee : assignees) {
                ps.setLong(1, taskId);
                ps.setLong(2, assignee.userId());
                ps.setBigDecimal(3, assignee.allocationPercent());
                ps.addBatch();
            }
            ps.executeBatch();
        } catch (SQLException e) {
            throw Sql.wrap(e);
        }
    }

    /** SHARED (sprints). sprintId null = backlog. Keeps assignees, comments, blockers and history. */
    public void moveToSprint(Connection c, long taskId, Long sprintId) {
        Sql.update(c, """
                UPDATE tasks SET sprint_id = ?, updated_at = now(), version = version + 1
                WHERE task_id = ?
                """, params(sprintId, taskId));
    }

    public void delete(Connection c, long taskId) {
        Sql.update(c, "DELETE FROM tasks WHERE task_id = ?", List.of(taskId));
    }

    // ---- lookups the task services need ------------------------------------

    public Optional<SprintRef> findSprint(Connection c, long sprintId) {
        return Sql.one(c, "SELECT sprint_id, project_id, name, status FROM sprints WHERE sprint_id = ?",
                List.of(sprintId), rs -> new SprintRef(rs.getLong("sprint_id"), rs.getLong("project_id"),
                        rs.getString("name"), rs.getString("status")));
    }

    /** Which of the given users belong to the team. */
    public Set<Long> findTeamMemberIds(Connection c, long teamId, Collection<Long> userIds) {
        if (userIds.isEmpty()) {
            return Set.of();
        }
        return new HashSet<>(Sql.list(c,
                "SELECT user_id FROM team_memberships WHERE team_id = ? AND user_id = ANY(?)",
                List.of(teamId, Sql.longArray(c, List.copyOf(userIds))), rs -> rs.getLong(1)));
    }

    public List<Long> findTeamLeadIds(Connection c, long teamId) {
        return Sql.list(c, "SELECT user_id FROM team_memberships WHERE team_id = ? AND role = 'LEAD' ORDER BY user_id",
                List.of(teamId), rs -> rs.getLong(1));
    }

    // ---- internals ---------------------------------------------------------

    private static void appendMine(StringBuilder sql, List<Object> params, long userId) {
        sql.append("""
                JOIN projects p ON p.project_id = t.project_id AND p.archived_at IS NULL
                JOIN team_memberships m ON m.team_id = p.team_id AND m.user_id = ?
                WHERE EXISTS (SELECT 1 FROM task_assignees mine WHERE mine.task_id = t.task_id AND mine.user_id = ?)
                  AND\s""").append(IS_BOARD_TASK);
        params.add(userId);
        params.add(userId);
    }

    private static void appendFilter(StringBuilder sql, List<Object> params, TaskFilter filter) {
        if (filter == null) {
            return;
        }
        if (filter.status() != null) {
            sql.append(" AND t.status = ?");
            params.add(filter.status());
        }
        if (filter.assigneeId() != null) {
            sql.append(" AND EXISTS (SELECT 1 FROM task_assignees fa WHERE fa.task_id = t.task_id AND fa.user_id = ?)");
            params.add(filter.assigneeId());
        }
        if (filter.backlog()) {
            sql.append(" AND t.sprint_id IS NULL");
        } else if (filter.sprintId() != null) {
            sql.append(" AND t.sprint_id = ?");
            params.add(filter.sprintId());
        }
        if (filter.overdue()) {
            sql.append(" AND t.status <> 'DONE' AND t.due_date < CURRENT_DATE");
        }
        if (filter.q() != null && !filter.q().isBlank()) {
            String pattern = Sql.likePattern(filter.q().trim());
            sql.append(" AND (t.title ILIKE ? ESCAPE '\\' OR t.description ILIKE ? ESCAPE '\\')");
            params.add(pattern);
            params.add(pattern);
        }
    }

    /** Requires "LEFT JOIN sprints s" in the query. Ties always break on task_id so paging is stable. */
    private static void appendOrderAndPage(StringBuilder sql, List<Object> params, TaskFilter filter, PageRequest page) {
        TaskSort sort = filter == null || filter.sort() == null ? TaskSort.dueDate : filter.sort();
        String dir = filter != null && filter.descending() ? "DESC" : "ASC";
        sql.append("\nORDER BY ");
        switch (sort) {
            case dueDate -> sql.append("t.due_date ").append(dir).append(" NULLS LAST");
            case effort -> sql.append(EFFORT_POINTS_SQL).append(' ').append(dir)
                    .append(", t.due_date ASC NULLS LAST");
            case sprint -> sql.append("s.start_date ").append(dir).append(" NULLS LAST")
                    .append(", t.due_date ASC NULLS LAST");
        }
        sql.append(", t.task_id ").append(dir).append(" LIMIT ? OFFSET ?");
        PageRequest p = page == null ? PageRequest.first() : page;
        params.add(p.limit());
        params.add(p.offset());
    }

    private Optional<Task> first(Connection c, String sql, List<?> params) {
        List<Task> tasks = withAssignees(c, sql, params);
        return tasks.isEmpty() ? Optional.empty() : Optional.of(tasks.get(0));
    }

    /** Runs a task query, then loads every row's assignees in one more query. */
    private List<Task> withAssignees(Connection c, String sql, List<?> params) {
        List<Task> rows = Sql.list(c, sql, params, TaskDao::mapTask);
        if (rows.isEmpty()) {
            return rows;
        }
        List<Long> ids = rows.stream().map(Task::taskId).toList();
        Map<Long, List<Assignee>> byTask = new HashMap<>();
        Sql.list(c, """
                SELECT a.task_id, a.user_id, u.display_name, a.allocation_percent
                FROM task_assignees a
                JOIN users u ON u.user_id = a.user_id
                WHERE a.task_id = ANY(?)
                ORDER BY a.task_id, a.allocation_percent DESC NULLS LAST, u.display_name, a.user_id
                """, List.of(Sql.longArray(c, ids)), rs -> {
            byTask.computeIfAbsent(rs.getLong("task_id"), id -> new ArrayList<>()).add(new Assignee(
                    rs.getLong("user_id"), rs.getString("display_name"), rs.getBigDecimal("allocation_percent")));
            return null;
        });
        return rows.stream().map(t -> withAssigneeList(t, byTask.getOrDefault(t.taskId(), List.of()))).toList();
    }

    private static Task mapTask(ResultSet rs) throws SQLException {
        String suggestion = rs.getString("suggestion_status");
        return new Task(
                rs.getLong("task_id"),
                rs.getLong("project_id"),
                Sql.nullableLong(rs, "sprint_id"),
                rs.getString("title"),
                rs.getString("description"),
                Sql.date(rs, "due_date"),
                EffortLevel.valueOf(rs.getString("effort")),
                TaskStatus.valueOf(rs.getString("status")),
                suggestion == null ? null : SuggestionStatus.valueOf(suggestion),
                Sql.nullableLong(rs, "suggested_by"),
                rs.getLong("created_by"),
                Sql.instant(rs, "created_at"),
                Sql.instant(rs, "updated_at"),
                rs.getInt("version"),
                List.of(),
                rs.getBoolean("overdue"),
                LateRiskStatus.UNKNOWN);
    }

    private static Task withAssigneeList(Task t, List<Assignee> assignees) {
        return new Task(t.taskId(), t.projectId(), t.sprintId(), t.title(), t.description(), t.dueDate(), t.effort(),
                t.status(), t.suggestionStatus(), t.suggestedBy(), t.createdBy(), t.createdAt(), t.updatedAt(),
                t.version(), List.copyOf(assignees), t.overdue(), t.lateRisk());
    }

    /** List.of() rejects nulls; SQL parameters are often null. */
    private static List<Object> params(Object... values) {
        List<Object> list = new ArrayList<>(values.length);
        java.util.Collections.addAll(list, values);
        return list;
    }
}
