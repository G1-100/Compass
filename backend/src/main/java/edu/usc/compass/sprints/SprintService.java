package edu.usc.compass.sprints;

import edu.usc.compass.auth.Permission;
import edu.usc.compass.auth.model.AuthContext;
import edu.usc.compass.common.ApiException;
import edu.usc.compass.common.Validator;
import edu.usc.compass.common.VersionRequest;
import edu.usc.compass.common.db.Database;
import edu.usc.compass.notifications.NotificationService;
import edu.usc.compass.notifications.model.NotificationModels.NotificationRequest;
import edu.usc.compass.notifications.model.NotificationModels.NotificationType;
import edu.usc.compass.projects.ProjectService;
import edu.usc.compass.sprints.SprintDtos.CompleteSprintRequest;
import edu.usc.compass.sprints.SprintDtos.CreateSprintRequest;
import edu.usc.compass.sprints.SprintDtos.UpdateSprintRequest;
import edu.usc.compass.sprints.dao.SprintDao;
import edu.usc.compass.sprints.model.SprintModels.Sprint;
import edu.usc.compass.sprints.model.SprintModels.SprintCompletionResult;
import edu.usc.compass.sprints.model.SprintModels.SprintStatus;
import edu.usc.compass.tasks.ActivityService;
import edu.usc.compass.tasks.dao.TaskDao;
import edu.usc.compass.tasks.model.TaskModels.ActivityType;
import edu.usc.compass.tasks.model.TaskModels.Assignee;
import edu.usc.compass.tasks.model.TaskModels.Task;
import edu.usc.compass.tasks.model.TaskModels.TaskStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Sprint lifecycle PLANNED -> ACTIVE -> COMPLETED (Detailed Design 3.2.5).
 * Owner: Siya. Tests: Black box 9, White box 8 & 17, Regression 4, Stress 11 & 12.
 */
public class SprintService {

    private static final Logger log = LoggerFactory.getLogger(SprintService.class);

    private static final int NAME_MAX = 100;
    private static final String BACKLOG = "Backlog";

    private final Database db;
    private final SprintDao sprintDao;
    private final TaskDao taskDao;
    private final ProjectService projects;
    private final ActivityService activity;
    private final NotificationService notifications;

    public SprintService(Database db, SprintDao sprintDao, TaskDao taskDao, ProjectService projects,
                         ActivityService activity, NotificationService notifications) {
        this.db = db;
        this.sprintDao = sprintDao;
        this.taskDao = taskDao;
        this.projects = projects;
        this.activity = activity;
        this.notifications = notifications;
    }

    /** GET /api/projects/{projectId}/sprints. Team member. */
    public List<Sprint> list(AuthContext ctx, long projectId) {
        return db.withConnection(c -> {
            projects.requirePermission(c, ctx, projectId, Permission.VIEW_WORKSPACE);
            return sprintDao.findByProject(c, projectId);
        });
    }

    /** POST /api/projects/{projectId}/sprints. Team lead. Name required; endDate after startDate. */
    public Sprint create(AuthContext ctx, long projectId, CreateSprintRequest req) {
        return db.inTransaction(c -> {
            projects.requirePermission(c, ctx, projectId, Permission.MANAGE_SPRINTS);
            validate(req.name(), req.startDate(), req.endDate());
            long sprintId = sprintDao.insert(c, projectId, req.name().trim(), req.startDate(), req.endDate());
            return requireSprint(c, sprintId);
        });
    }

    /** PATCH /api/sprints/{sprintId}. Team lead; version-checked. Fields left null keep their current value. */
    public Sprint update(AuthContext ctx, long sprintId, UpdateSprintRequest req) {
        return db.inTransaction(c -> {
            Sprint current = requireSprint(c, sprintId);
            projects.requirePermission(c, ctx, current.projectId(), Permission.MANAGE_SPRINTS);
            String name = req.name() != null ? req.name() : current.name();
            LocalDate start = req.startDate() != null ? req.startDate() : current.startDate();
            LocalDate end = req.endDate() != null ? req.endDate() : current.endDate();
            validate(name, start, end);
            if (!sprintDao.update(c, sprintId, name.trim(), start, end, req.version())) {
                throw ApiException.versionConflict(requireSprint(c, sprintId));
            }
            return requireSprint(c, sprintId);
        });
    }

    /** POST /api/sprints/{sprintId}/start. Team lead. Only PLANNED -> ACTIVE (409 otherwise). */
    public Sprint start(AuthContext ctx, long sprintId, VersionRequest req) {
        return db.inTransaction(c -> {
            Sprint sprint = lockSprint(c, sprintId);
            projects.requirePermission(c, ctx, sprint.projectId(), Permission.MANAGE_SPRINTS);
            requireCurrentVersion(sprint, req.version());
            if (sprint.status() != SprintStatus.PLANNED) {
                throw ApiException.invalidState("Only a planned sprint can be started.");
            }
            sprintDao.updateStatus(c, sprintId, SprintStatus.ACTIVE, sprint.version() + 1);
            activity.record(c, null, sprintId, ctx.userId(), ActivityType.SPRINT_STARTED,
                    SprintStatus.PLANNED.name(), SprintStatus.ACTIVE.name());
            return requireSprint(c, sprintId);
        });
    }

    /**
     * POST /api/sprints/{sprintId}/complete — the CompleteSprint pseudocode, in ONE transaction:
     * lock sprint, verify lead, version check (409), not already completed (409), split Done vs unfinished,
     * validate target (same project, PLANNED) or use backlog, move unfinished tasks
     * (TaskDao.moveToSprint) with an activity entry each, mark sprint COMPLETED with version + 1,
     * record SPRINT_COMPLETED. Any failure rolls everything back. Notify assignees of moved tasks.
     */
    public SprintCompletionResult completeSprint(AuthContext ctx, long sprintId, CompleteSprintRequest req) {
        Completion completion = db.inTransaction(c -> complete(c, ctx, sprintId, req));
        queueNotifications(completion.notifications());
        return completion.result();
    }

    /** DELETE /api/sprints/{sprintId}. Team lead. Only PLANNED; its tasks return to the backlog. */
    public void delete(AuthContext ctx, long sprintId) {
        db.inTransaction(c -> {
            Sprint sprint = lockSprint(c, sprintId);
            projects.requirePermission(c, ctx, sprint.projectId(), Permission.MANAGE_SPRINTS);
            if (sprint.status() != SprintStatus.PLANNED) {
                throw ApiException.invalidState("Only a planned sprint can be deleted.");
            }
            for (Task task : taskDao.findBySprint(c, sprintId)) {
                taskDao.moveToSprint(c, task.taskId(), null);
                activity.record(c, task.taskId(), null, ctx.userId(), ActivityType.TASK_RETURNED_TO_BACKLOG,
                        sprint.name(), BACKLOG);
            }
            sprintDao.delete(c, sprintId);
            return null;
        });
    }

    // ---- CompleteSprint ---------------------------------------------------

    /** everything CompleteSprint decided, so notifications can be queued after the commit. */
    private record Completion(SprintCompletionResult result, List<NotificationRequest> notifications) {
    }

    private Completion complete(Connection c, AuthContext ctx, long sprintId, CompleteSprintRequest req)
            throws SQLException {
        Sprint sprint = lockSprint(c, sprintId);
        projects.requirePermission(c, ctx, sprint.projectId(), Permission.MANAGE_SPRINTS);
        requireCurrentVersion(sprint, req.version());
        if (sprint.status() == SprintStatus.COMPLETED) {
            throw ApiException.invalidState("This sprint is already completed.");
        }
        Sprint target = req.targetSprintId() == null ? null : requireTarget(c, sprint, req.targetSprintId());

        List<Long> completedIds = new ArrayList<>();
        List<Task> unfinished = new ArrayList<>();
        for (Task task : taskDao.findBySprint(c, sprintId)) {
            if (task.status() == TaskStatus.DONE) {
                completedIds.add(task.taskId());
            } else {
                unfinished.add(task);
            }
        }

        Long targetId = target == null ? null : target.sprintId();
        ActivityType movedType = target == null
                ? ActivityType.TASK_RETURNED_TO_BACKLOG : ActivityType.TASK_MOVED_TO_NEXT_SPRINT;
        String destination = target == null ? BACKLOG : target.name();
        List<Long> movedIds = new ArrayList<>();
        for (Task task : unfinished) {
            taskDao.moveToSprint(c, task.taskId(), targetId);
            activity.record(c, task.taskId(), null, ctx.userId(), movedType, sprint.name(), destination);
            movedIds.add(task.taskId());
        }

        sprintDao.updateStatus(c, sprintId, SprintStatus.COMPLETED, sprint.version() + 1);
        activity.record(c, null, sprintId, ctx.userId(), ActivityType.SPRINT_COMPLETED,
                sprint.status().name(), SprintStatus.COMPLETED.name());

        SprintCompletionResult result =
                new SprintCompletionResult(requireSprint(c, sprintId), targetId, completedIds, movedIds);
        return new Completion(result, movedTaskNotifications(ctx, sprint, destination, unfinished));
    }

    /** the target must be another PLANNED sprint of the same project. */
    private Sprint requireTarget(Connection c, Sprint sprint, long targetId) throws SQLException {
        Sprint target = sprintDao.findById(c, targetId).orElse(null);
        if (target == null || target.projectId() != sprint.projectId() || target.sprintId() == sprint.sprintId()) {
            throw ApiException.validation("targetSprintId", "Choose another sprint from this project.");
        }
        if (target.status() != SprintStatus.PLANNED) {
            throw ApiException.invalidState("Unfinished tasks can only move to a planned sprint.");
        }
        return target;
    }

    /** one notification per assignee (not the person who completed the sprint) with their own task count. */
    private List<NotificationRequest> movedTaskNotifications(AuthContext ctx, Sprint sprint, String destination,
                                                             List<Task> movedTasks) {
        Map<Long, Integer> movedPerUser = new LinkedHashMap<>();
        for (Task task : movedTasks) {
            for (Assignee assignee : task.assignees()) {
                if (assignee.userId() != ctx.userId()) {
                    movedPerUser.merge(assignee.userId(), 1, Integer::sum);
                }
            }
        }
        List<NotificationRequest> requests = new ArrayList<>();
        movedPerUser.forEach((userId, count) -> requests.add(new NotificationRequest(
                List.of(userId), NotificationType.TASK_MOVED, sprint.projectId(), null,
                sprint.name() + " completed: " + count + " of your tasks moved to " + destination + ".", true)));
        return requests;
    }

    /** after the commit, a notification problem must never undo a completed sprint. */
    private void queueNotifications(List<NotificationRequest> requests) {
        if (requests.isEmpty()) {
            return;
        }
        try {
            db.inTransaction(c -> {
                requests.forEach(request -> notifications.notify(c, request));
                return null;
            });
        } catch (RuntimeException e) {
            log.warn("Sprint was completed but its notifications could not be queued.", e);
        }
    }

    // ---- helpers ----------------------------------------------------------

    private void validate(String name, LocalDate startDate, LocalDate endDate) {
        new Validator()
                .lengthBetween("name", name, 1, NAME_MAX)
                .required("startDate", startDate)
                .required("endDate", endDate)
                .dateOrder("startDate", startDate, "endDate", endDate)
                .throwIfInvalid();
    }

    private Sprint requireSprint(Connection c, long sprintId) throws SQLException {
        return sprintDao.findById(c, sprintId).orElseThrow(ApiException::notFound);
    }

    private Sprint lockSprint(Connection c, long sprintId) throws SQLException {
        return sprintDao.findForUpdate(c, sprintId).orElseThrow(ApiException::notFound);
    }

    private void requireCurrentVersion(Sprint sprint, int submittedVersion) {
        if (sprint.version() != submittedVersion) {
            throw ApiException.versionConflict(sprint);
        }
    }
}
