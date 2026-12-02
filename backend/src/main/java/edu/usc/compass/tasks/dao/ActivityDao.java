package edu.usc.compass.tasks.dao;

import edu.usc.compass.common.PageRequest;
import edu.usc.compass.tasks.model.TaskModels.ActivityEntry;
import edu.usc.compass.tasks.model.TaskModels.ActivityType;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** SQL for task_activity. Owner: Adam. */
public class ActivityDao {

    public void insert(Connection c, Long taskId, Long sprintId, long actorUserId, ActivityType type, String oldValue, String newValue) {
        List<Object> params = new ArrayList<>();
        Collections.addAll(params, taskId, sprintId, actorUserId, type, oldValue, newValue);
        Sql.update(c, """
                INSERT INTO task_activity (task_id, sprint_id, actor_user_id, activity_type, old_value, new_value)
                VALUES (?, ?, ?, ?, ?, ?)
                """, params);
    }

    /** Chronological order. */
    public List<ActivityEntry> findByTask(Connection c, long taskId, PageRequest page) {
        return Sql.list(c, """
                SELECT a.activity_id, a.task_id, a.sprint_id, a.actor_user_id, u.display_name, a.activity_type,
                       a.old_value, a.new_value, a.created_at
                FROM task_activity a
                LEFT JOIN users u ON u.user_id = a.actor_user_id
                WHERE a.task_id = ?
                ORDER BY a.created_at, a.activity_id
                LIMIT ? OFFSET ?
                """, List.of(taskId, page.limit(), page.offset()), ActivityDao::map);
    }

    public long countByTask(Connection c, long taskId) {
        return Sql.count(c, "SELECT count(*) FROM task_activity WHERE task_id = ?", List.of(taskId));
    }

    private static ActivityEntry map(ResultSet rs) throws SQLException {
        return new ActivityEntry(
                rs.getLong("activity_id"),
                Sql.nullableLong(rs, "task_id"),
                Sql.nullableLong(rs, "sprint_id"),
                Sql.nullableLong(rs, "actor_user_id"),
                rs.getString("display_name"),
                ActivityType.valueOf(rs.getString("activity_type")),
                rs.getString("old_value"),
                rs.getString("new_value"),
                Sql.instant(rs, "created_at"));
    }
}
