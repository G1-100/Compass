package edu.usc.compass.sprints;

import edu.usc.compass.auth.model.AuthContext;
import edu.usc.compass.auth.model.SystemRole;
import edu.usc.compass.common.db.Database;
import edu.usc.compass.common.db.SqlWork;
import edu.usc.compass.sprints.model.SprintModels.Sprint;
import edu.usc.compass.sprints.model.SprintModels.SprintStatus;
import edu.usc.compass.tasks.model.EffortLevel;
import edu.usc.compass.tasks.model.TaskModels.Assignee;
import edu.usc.compass.tasks.model.TaskModels.Task;
import edu.usc.compass.tasks.model.TaskModels.TaskStatus;
import edu.usc.compass.workload.model.WorkloadModels.LateRiskStatus;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Builders and a transaction-aware Database mock shared by the sprint and milestone tests. Owner: Siya. */
public final class TestSupport {

    public static final long PROJECT_ID = 1L;
    public static final long LEAD_ID = 2L;

    private TestSupport() {
    }

    /** A Database mock that behaves like the real one: commit on success, rollback and rethrow on any error. */
    public static Database transactionalDatabase(Connection conn) throws SQLException {
        Database db = mock(Database.class);
        when(db.inTransaction(any())).thenAnswer(invocation -> {
            SqlWork<?> work = invocation.getArgument(0);
            try {
                Object result = work.run(conn);
                conn.commit();
                return result;
            } catch (Exception e) {
                conn.rollback();
                throw e;
            }
        });
        when(db.withConnection(any())).thenAnswer(invocation -> {
            SqlWork<?> work = invocation.getArgument(0);
            return work.run(conn);
        });
        return db;
    }

    public static AuthContext user(long userId) {
        return new AuthContext(userId, "user" + userId + "@usc.edu", "User " + userId, SystemRole.USER, Map.of());
    }

    public static Sprint sprint(long sprintId, long projectId, SprintStatus status, int version) {
        return new Sprint(sprintId, projectId, "Sprint " + sprintId, LocalDate.of(2026, 11, 1),
                LocalDate.of(2026, 11, 14), status, null, version);
    }

    public static Task task(long taskId, Long sprintId, TaskStatus status, long... assigneeIds) {
        List<Assignee> assignees = Arrays.stream(assigneeIds)
                .mapToObj(id -> new Assignee(id, "User " + id, null))
                .toList();
        return new Task(taskId, PROJECT_ID, sprintId, "Task " + taskId, null, null, EffortLevel.MODERATE, status,
                null, null, LEAD_ID, Instant.EPOCH, Instant.EPOCH, 1, assignees, false, LateRiskStatus.UNKNOWN);
    }
}
