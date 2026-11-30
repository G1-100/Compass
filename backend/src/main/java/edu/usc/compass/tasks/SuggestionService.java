package edu.usc.compass.tasks;

import edu.usc.compass.auth.Permission;
import edu.usc.compass.auth.PermissionService;
import edu.usc.compass.auth.model.AuthContext;
import edu.usc.compass.common.ApiException;
import edu.usc.compass.common.Page;
import edu.usc.compass.common.PageRequest;
import edu.usc.compass.common.db.Database;
import edu.usc.compass.notifications.NotificationService;
import edu.usc.compass.notifications.model.NotificationModels.NotificationRequest;
import edu.usc.compass.notifications.model.NotificationModels.NotificationType;
import edu.usc.compass.projects.ProjectService;
import edu.usc.compass.tasks.TaskDtos.ApproveSuggestionRequest;
import edu.usc.compass.tasks.TaskDtos.SuggestTaskRequest;
import edu.usc.compass.tasks.dao.TaskDao;
import edu.usc.compass.tasks.model.EffortLevel;
import edu.usc.compass.tasks.model.TaskModels.ActivityType;
import edu.usc.compass.tasks.model.TaskModels.SuggestionStatus;
import edu.usc.compass.tasks.model.TaskModels.Task;

import java.sql.Connection;
import java.time.LocalDate;
import java.util.List;

/**
 * Member task suggestions that a lead approves or rejects. Suggestions are tasks rows with
 * suggestion_status = PENDING and never appear on the board until APPROVED.
 * Owner: Adam. Tests: Black box 5, Regression 9 & 10.
 *
 * <p>"Exactly once": approve and reject lock the row and only act on PENDING, so a double click, a retry, or a
 * lead approving while another rejects gets 409 INVALID_STATE instead of a second task or a second history entry.
 */
public class SuggestionService {

    private final Database db;
    private final TaskDao taskDao;
    private final ProjectService projects;
    private final PermissionService permissions;
    private final ActivityService activity;
    private final NotificationService notifications;

    public SuggestionService(Database db, TaskDao taskDao, ProjectService projects, PermissionService permissions,
                             ActivityService activity, NotificationService notifications) {
        this.db = db;
        this.taskDao = taskDao;
        this.projects = projects;
        this.permissions = permissions;
        this.activity = activity;
        this.notifications = notifications;
    }

    /**
     * GET /api/projects/{projectId}/tasks/suggestions. Team member. Leads see every pending suggestion;
     * members see only their own. Newest first.
     */
    public Page<Task> listPending(AuthContext ctx, long projectId, PageRequest page) {
        return db.withConnection(c -> {
            long teamId = projects.requirePermission(c, ctx, projectId, Permission.VIEW_WORKSPACE);
            Long onlyBy = permissions.has(ctx, Permission.MANAGE_TASKS, teamId) ? null : ctx.userId();
            return Page.of(taskDao.findPendingSuggestions(c, projectId, onlyBy, page), page,
                    taskDao.countPendingSuggestions(c, projectId, onlyBy));
        });
    }

    /** POST /api/projects/{projectId}/tasks/suggestions. Team member. Stored as PENDING; leads notified. */
    public Task suggest(AuthContext ctx, long projectId, SuggestTaskRequest req) {
        if (req == null) {
            throw ApiException.badRequest("A request body is required.");
        }
        return db.inTransaction(c -> {
            long teamId = projects.requirePermission(c, ctx, projectId, Permission.SUGGEST_TASKS);
            TaskInputs.validate(req.title(), req.description(), req.effort());
            String title = req.title().trim();
            long taskId = taskDao.insert(c, projectId, null, title, TaskInputs.clean(req.description()), req.dueDate(),
                    req.effort(), SuggestionStatus.PENDING, ctx.userId(), ctx.userId());
            activity.record(c, taskId, null, ctx.userId(), ActivityType.SUGGESTION_SUBMITTED, null, title);

            List<Long> leads = taskDao.findTeamLeadIds(c, teamId).stream().filter(id -> id != ctx.userId()).toList();
            if (!leads.isEmpty()) {
                notifications.notify(c, new NotificationRequest(leads, NotificationType.SUGGESTION_SUBMITTED, projectId,
                        taskId, ctx.displayName() + " suggested a task: " + TaskInputs.quoted(title) + ".", false));
            }
            return require(c, taskId);
        });
    }

    /**
     * POST /api/tasks/{taskId}/approve. Team lead. Lock the row; only PENDING can be approved (409 otherwise,
     * so a double click never creates two tasks). Apply optional edits, set APPROVED.
     */
    public Task approve(AuthContext ctx, long taskId, ApproveSuggestionRequest req) {
        if (req == null) {
            throw ApiException.badRequest("A request body is required.");
        }
        return db.inTransaction(c -> {
            Task current = lock(c, taskId);
            projects.requirePermission(c, ctx, current.projectId(), Permission.MANAGE_TASKS);
            requirePending(current, "approved");
            if (current.version() != req.version()) {
                throw ApiException.versionConflict(current);
            }

            String title = req.title() != null ? req.title() : current.title();
            String description = req.description() != null ? req.description() : current.description();
            EffortLevel effort = req.effort() != null ? req.effort() : current.effort();
            LocalDate dueDate = req.dueDate() != null ? req.dueDate() : current.dueDate();
            TaskInputs.validate(title, description, effort);
            TaskInputs.requireSprint(taskDao, c, current.projectId(), req.sprintId());

            Task approved = new Task(current.taskId(), current.projectId(), req.sprintId(), title.trim(),
                    TaskInputs.clean(description), dueDate, effort, current.status(), current.suggestionStatus(),
                    current.suggestedBy(), current.createdBy(), current.createdAt(), current.updatedAt(),
                    current.version(), current.assignees(), current.overdue(), current.lateRisk());
            if (!taskDao.update(c, approved, req.version())) {
                throw ApiException.versionConflict(require(c, taskId));
            }
            taskDao.setSuggestionStatus(c, taskId, SuggestionStatus.APPROVED);
            activity.record(c, taskId, req.sprintId(), ctx.userId(), ActivityType.SUGGESTION_APPROVED,
                    SuggestionStatus.PENDING.name(), SuggestionStatus.APPROVED.name());
            notifySuggester(c, ctx, current, NotificationType.SUGGESTION_APPROVED,
                    ctx.displayName() + " approved your suggestion " + TaskInputs.quoted(approved.title())
                            + ". It's on the board now.");
            return require(c, taskId);
        });
    }

    /** Called by TaskService.delete for a PENDING suggestion: mark REJECTED and record one rejection activity. */
    public void reject(AuthContext ctx, long taskId) {
        db.inTransaction(c -> {
            Task current = lock(c, taskId);
            projects.requirePermission(c, ctx, current.projectId(), Permission.MANAGE_TASKS);
            requirePending(current, "rejected");
            taskDao.setSuggestionStatus(c, taskId, SuggestionStatus.REJECTED);
            activity.record(c, taskId, null, ctx.userId(), ActivityType.SUGGESTION_REJECTED,
                    SuggestionStatus.PENDING.name(), SuggestionStatus.REJECTED.name());
            notifySuggester(c, ctx, current, NotificationType.SUGGESTION_REJECTED,
                    ctx.displayName() + " didn't add your suggestion " + TaskInputs.quoted(current.title())
                            + " to the board.");
            return null;
        });
    }

    // ---- helpers -------------------------------------------------------------

    private Task lock(Connection c, long taskId) {
        return taskDao.findForUpdate(c, taskId).orElseThrow(ApiException::notFound);
    }

    private Task require(Connection c, long taskId) {
        return taskDao.findById(c, taskId).orElseThrow(ApiException::notFound);
    }

    private static void requirePending(Task task, String action) {
        if (task.suggestionStatus() == SuggestionStatus.PENDING) {
            return;
        }
        if (task.suggestionStatus() == null) {
            throw ApiException.invalidState("This task isn't a suggestion, so it can't be " + action + ".");
        }
        throw ApiException.invalidState("This suggestion was already " + task.suggestionStatus().name().toLowerCase()
                + ".");
    }

    private void notifySuggester(Connection c, AuthContext ctx, Task task, NotificationType type, String message) {
        Long suggester = task.suggestedBy();
        if (suggester != null && suggester != ctx.userId()) {
            notifications.notify(c, new NotificationRequest(List.of(suggester), type, task.projectId(), task.taskId(),
                    message, false));
        }
    }
}
