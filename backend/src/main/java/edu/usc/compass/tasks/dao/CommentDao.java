package edu.usc.compass.tasks.dao;

import edu.usc.compass.common.PageRequest;
import edu.usc.compass.tasks.model.TaskModels.Comment;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** SQL for task_comments. Owner: Adam. */
public class CommentDao {

    /** Shown when the author's account was deleted (author_id is set to NULL). */
    static final String FORMER_MEMBER = "Former member";

    private static final String SELECT_COMMENT = """
            SELECT cm.comment_id, cm.task_id, cm.author_id, u.display_name, cm.comment_text, cm.created_at
            FROM task_comments cm
            LEFT JOIN users u ON u.user_id = cm.author_id
            """;

    public long insert(Connection c, long taskId, long authorId, String text) {
        return Sql.insertReturningId(c,
                "INSERT INTO task_comments (task_id, author_id, comment_text) VALUES (?, ?, ?) RETURNING comment_id",
                List.of(taskId, authorId, text));
    }

    public Optional<Comment> findById(Connection c, long commentId) {
        return Sql.one(c, SELECT_COMMENT + "WHERE cm.comment_id = ?", List.of(commentId), CommentDao::map);
    }

    /** Oldest first. */
    public List<Comment> findByTask(Connection c, long taskId, PageRequest page) {
        return Sql.list(c, SELECT_COMMENT + "WHERE cm.task_id = ? ORDER BY cm.created_at, cm.comment_id LIMIT ? OFFSET ?",
                List.of(taskId, page.limit(), page.offset()), CommentDao::map);
    }

    public long countByTask(Connection c, long taskId) {
        return Sql.count(c, "SELECT count(*) FROM task_comments WHERE task_id = ?", List.of(taskId));
    }

    /** SHARED (drift detection). Latest comment the user posted on any task in the project. */
    public Optional<Instant> findLastCommentBy(Connection c, long projectId, long userId) {
        return Sql.one(c, """
                SELECT max(cm.created_at) AS last_comment
                FROM task_comments cm
                JOIN tasks t ON t.task_id = cm.task_id
                WHERE t.project_id = ? AND cm.author_id = ?
                """, List.of(projectId, userId), rs -> Sql.instant(rs, "last_comment"));
    }

    private static Comment map(ResultSet rs) throws SQLException {
        String name = rs.getString("display_name");
        return new Comment(
                rs.getLong("comment_id"),
                rs.getLong("task_id"),
                Sql.nullableLong(rs, "author_id"),
                name == null ? FORMER_MEMBER : name,
                rs.getString("comment_text"),
                Sql.instant(rs, "created_at"));
    }
}
