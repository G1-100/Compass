package edu.usc.compass.tasks;

import edu.usc.compass.auth.Permission;
import edu.usc.compass.auth.model.AuthContext;
import edu.usc.compass.common.Page;
import edu.usc.compass.common.PageRequest;
import edu.usc.compass.common.db.Database;
import edu.usc.compass.projects.ProjectService;
import edu.usc.compass.tasks.dao.ActivityDao;
import edu.usc.compass.tasks.dao.TaskDao;
import edu.usc.compass.tasks.model.TaskModels.ActivityEntry;
import edu.usc.compass.tasks.model.TaskModels.ActivityType;

import java.sql.Connection;

/** Change history for the task activity modal. Owner: Adam. Tests: Regression 7, Stress 17. */
public class ActivityService {

    private final Database db;
    private final ActivityDao activityDao;
    private final TaskDao taskDao;
    private final ProjectService projects;

    public ActivityService(Database db, ActivityDao activityDao, TaskDao taskDao, ProjectService projects) {
        this.db = db;
        this.activityDao = activityDao;
        this.taskDao = taskDao;
        this.projects = projects;
    }

    /**
     * SHARED CONTRACT (Siya's CompleteSprint calls this as RecordActivity). Inserts one task_activity row
     * inside the caller's transaction. Pass taskId for task events, sprintId for sprint events.
     * Viewing a task must never call this.
     */
    public void record(Connection c, Long taskId, Long sprintId, long actorUserId, ActivityType type,
                       String oldValue, String newValue) {
        activityDao.insert(c, taskId, sprintId, actorUserId, type, oldValue, newValue);
    }

    /** GET /api/tasks/{taskId}/activity. Team member. Chronological, paged. */
    public Page<ActivityEntry> list(AuthContext ctx, long taskId, PageRequest page) {
        return db.withConnection(c -> {
            long projectId = taskDao.findProjectId(c, taskId);
            projects.requirePermission(c, ctx, projectId, Permission.VIEW_WORKSPACE);
            return Page.of(activityDao.findByTask(c, taskId, page), page, activityDao.countByTask(c, taskId));
        });
    }
}
