package edu.usc.compass.tasks;

import edu.usc.compass.auth.Permission;
import edu.usc.compass.auth.PermissionService;
import edu.usc.compass.auth.model.AuthContext;
import edu.usc.compass.common.ApiException;
import edu.usc.compass.common.Page;
import edu.usc.compass.common.PageRequest;
import edu.usc.compass.common.Validator;
import edu.usc.compass.common.db.Database;
import edu.usc.compass.notifications.NotificationService;
import edu.usc.compass.notifications.model.NotificationModels.NotificationRequest;
import edu.usc.compass.notifications.model.NotificationModels.NotificationType;
import edu.usc.compass.projects.ProjectService;
import edu.usc.compass.tasks.TaskDtos.AssigneeInput;
import edu.usc.compass.tasks.TaskDtos.CreateTaskRequest;
import edu.usc.compass.tasks.TaskDtos.ReplaceAssigneesRequest;
import edu.usc.compass.tasks.TaskDtos.TaskFilter;
import edu.usc.compass.tasks.TaskDtos.UpdateStatusRequest;
import edu.usc.compass.tasks.TaskDtos.UpdateTaskRequest;
import edu.usc.compass.tasks.dao.TaskDao;
import edu.usc.compass.tasks.model.EffortLevel;
import edu.usc.compass.tasks.model.TaskModels.ActivityType;
import edu.usc.compass.tasks.model.TaskModels.Assignee;
import edu.usc.compass.tasks.model.TaskModels.SuggestionStatus;
import edu.usc.compass.tasks.model.TaskModels.Task;
import edu.usc.compass.tasks.model.TaskModels.TaskStatus;
import edu.usc.compass.workload.LateRiskDetector;
import edu.usc.compass.workload.WorkloadService;
import edu.usc.compass.workload.model.WorkloadModels.LateRiskStatus;

import java.math.BigDecimal;
import java.sql.Connection;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Task CRUD, status changes and assignment (Detailed Design 3.2).
 * Every change: version check (409), activity entry, notify assignees, and (for effort/assignee changes)
 * workloadService.onAssignmentsChanged.
 * Owner: Adam. Tests: Black box 4 & 8, White box 7, Regression 8 & 12, Stress 1 & 18.
 *
 * <p>Every write runs in one transaction: the row is locked (SELECT ... FOR UPDATE), the permission and version
 * are checked, the change, its activity entry and its notifications commit together, and any failure rolls all of
 * it back. A request that changes nothing (same values) succeeds without bumping the version or writing history.
 */
public class TaskService {

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final int ACTIVITY_PREVIEW = 200;

    private final Database db;
    private final TaskDao taskDao;
    private final ProjectService projects;
    private final PermissionService permissions;
    private final ActivityService activity;
    private final NotificationService notifications;
    private final WorkloadService workload;
    private final LateRiskDetector lateRisk;
    private final SuggestionService suggestions;
    private final Clock clock;

    public TaskService(Database db, TaskDao taskDao, ProjectService projects, PermissionService permissions,
                       ActivityService activity, NotificationService notifications, WorkloadService workload,
                       LateRiskDetector lateRisk, SuggestionService suggestions, Clock clock) {
        this.db = db;
        this.taskDao = taskDao;
        this.projects = projects;
        this.permissions = permissions;
        this.activity = activity;
        this.notifications = notifications;
        this.workload = workload;
        this.lateRisk = lateRisk;
        this.suggestions = suggestions;
        this.clock = clock;
    }

    /** GET /api/projects/{projectId}/tasks. Team member. Each task includes overdue + lateRisk. */
    public Page<Task> list(AuthContext ctx, long projectId, TaskFilter filter, PageRequest page) {
        return db.withConnection(c -> {
            projects.requirePermission(c, ctx, projectId, Permission.VIEW_WORKSPACE);
            List<Task> items = enrichAll(c, taskDao.findByProject(c, projectId, filter, page));
            return Page.of(items, page, taskDao.countByProject(c, projectId, filter));
        });
    }

    /** GET /api/users/me/tasks. The user's tasks across all teams. */
    public Page<Task> listMine(AuthContext ctx, TaskFilter filter, PageRequest page) {
        return db.withConnection(c -> {
            List<Task> items = enrichAll(c, taskDao.findAssignedToUser(c, ctx.userId(), filter, page));
            return Page.of(items, page, taskDao.countAssignedToUser(c, ctx.userId(), filter));
        });
    }

    /**
     * POST /api/projects/{projectId}/tasks. Team lead. Validate title (required, max 200), description
     * (max 5000), effort (required), sprint belongs to the project. Invalid input creates nothing.
     */
    public Task create(AuthContext ctx, long projectId, CreateTaskRequest req) {
        requireBody(req);
        return db.inTransaction(c -> {
            projects.requirePermission(c, ctx, projectId, Permission.MANAGE_TASKS);
            TaskInputs.validate(req.title(), req.description(), req.effort());
            TaskInputs.requireSprint(taskDao, c, projectId, req.sprintId());
            String title = req.title().trim();
            long taskId = taskDao.insert(c, projectId, req.sprintId(), title, TaskInputs.clean(req.description()),
                    req.dueDate(), req.effort(), null, null, ctx.userId());
            activity.record(c, taskId, null, ctx.userId(), ActivityType.TASK_CREATED, null, title);
            return load(c, taskId);
        });
    }

    /** GET /api/tasks/{taskId}. Team member. */
    public Task get(AuthContext ctx, long taskId) {
        return db.withConnection(c -> {
            Task task = taskDao.findById(c, taskId).orElseThrow(ApiException::notFound);
            long teamId = projects.requirePermission(c, ctx, task.projectId(), Permission.VIEW_WORKSPACE);
            requireVisible(ctx, teamId, task);
            return enrich(c, task);
        });
    }

    /** PATCH /api/tasks/{taskId}. Team lead; version-checked; assignees notified. */
    public Task update(AuthContext ctx, long taskId, UpdateTaskRequest req) {
        requireBody(req);
        return db.inTransaction(c -> {
            Task current = lock(c, taskId);
            projects.requirePermission(c, ctx, current.projectId(), Permission.MANAGE_TASKS);
            requireBoardTask(current);
            requireVersion(c, current, req.version());

            String title = req.title() != null ? req.title() : current.title();
            String description = req.description() != null ? req.description() : current.description();
            EffortLevel effort = req.effort() != null ? req.effort() : current.effort();
            LocalDate dueDate = Boolean.TRUE.equals(req.clearDueDate()) ? null
                    : req.dueDate() != null ? req.dueDate() : current.dueDate();
            Long sprintId = Boolean.TRUE.equals(req.moveToBacklog()) ? null
                    : req.sprintId() != null ? req.sprintId() : current.sprintId();

            TaskInputs.validate(title, description, effort);
            if (!Objects.equals(sprintId, current.sprintId())) {
                TaskInputs.requireSprint(taskDao, c, current.projectId(), sprintId);
            }

            Task edited = copy(current, sprintId, title.trim(), TaskInputs.clean(description), dueDate, effort);
            List<String> changed = recordEdits(c, ctx, current, edited);
            if (changed.isEmpty()) {
                return enrich(c, current);
            }
            if (!taskDao.update(c, edited, req.version())) {
                throw ApiException.versionConflict(load(c, taskId));
            }
            notifyAssignees(c, ctx, current, NotificationType.TASK_UPDATED,
                    ctx.displayName() + " updated " + TaskInputs.quoted(edited.title()) + ": "
                            + String.join(", ", changed) + ".", false);
            if (edited.effort() != current.effort() && current.status() != TaskStatus.DONE) {
                workload.onAssignmentsChanged(c, current.projectId());
            }
            return load(c, taskId);
        });
    }

    /** PATCH /api/tasks/{taskId}/status. Assignee (or lead/admin) via permissions.requireAssigneeOrLead. */
    public Task updateStatus(AuthContext ctx, long taskId, UpdateStatusRequest req) {
        requireBody(req);
        return db.inTransaction(c -> {
            Task current = lock(c, taskId);
            long teamId = projects.requirePermission(c, ctx, current.projectId(), Permission.UPDATE_OWN_TASK_STATUS);
            permissions.requireAssigneeOrLead(ctx, teamId, assigneeIds(current));
            requireBoardTask(current);
            new Validator().required("status", req.status()).throwIfInvalid();
            requireVersion(c, current, req.version());
            if (req.status() == current.status()) {
                return enrich(c, current);
            }

            if (!taskDao.updateStatus(c, taskId, req.status(), req.version())) {
                throw ApiException.versionConflict(load(c, taskId));
            }
            activity.record(c, taskId, null, ctx.userId(), ActivityType.STATUS_CHANGED,
                    current.status().name(), req.status().name());
            notifyAssignees(c, ctx, current, NotificationType.TASK_STATUS_CHANGED,
                    ctx.displayName() + " moved " + TaskInputs.quoted(current.title()) + " to "
                            + label(req.status()) + ".", false);
            if (req.status() == TaskStatus.DONE) {
                // Leads hear about finished work (HLR: leads notified when a task is completed).
                Set<Long> leads = new HashSet<>(taskDao.findTeamLeadIds(c, teamId));
                leads.removeAll(assigneeIds(current)); // assignees already got the status-change notice
                notifyUsers(c, ctx, leads, current, NotificationType.TASK_COMPLETED,
                        ctx.displayName() + " completed " + TaskInputs.quoted(current.title()) + ".", false);
            }
            // Done tasks stop counting toward workload, so only a move into or out of Done changes it.
            if (current.status() == TaskStatus.DONE || req.status() == TaskStatus.DONE) {
                workload.onAssignmentsChanged(c, current.projectId());
            }
            return load(c, taskId);
        });
    }

    /**
     * PUT /api/tasks/{taskId}/assignees. Team lead. Assignees must be team members; allocation percents,
     * if any are given, must all be given and total 100. Notify added and removed members.
     */
    public Task replaceAssignees(AuthContext ctx, long taskId, ReplaceAssigneesRequest req) {
        requireBody(req);
        return db.inTransaction(c -> {
            Task current = lock(c, taskId);
            long teamId = projects.requirePermission(c, ctx, current.projectId(), Permission.MANAGE_TASKS);
            requireBoardTask(current);
            requireVersion(c, current, req.version());
            List<AssigneeInput> next = validateAssignees(c, teamId, req.assignees());

            if (sameAssignments(current.assignees(), next)) {
                return enrich(c, current);
            }
            taskDao.replaceAssignees(c, taskId, next);
            if (!taskDao.bumpVersion(c, taskId, req.version())) {
                throw ApiException.versionConflict(load(c, taskId));
            }
            Task updated = load(c, taskId);
            activity.record(c, taskId, null, ctx.userId(), ActivityType.ASSIGNEES_CHANGED,
                    describe(current.assignees()), describe(updated.assignees()));

            Set<Long> before = assigneeIds(current);
            Set<Long> after = assigneeIds(updated);
            notifyUsers(c, ctx, minus(after, before), current, NotificationType.TASK_ASSIGNED,
                    ctx.displayName() + " assigned you to " + TaskInputs.quoted(current.title()) + ".", true);
            notifyUsers(c, ctx, minus(before, after), current, NotificationType.TASK_UNASSIGNED,
                    ctx.displayName() + " removed you from " + TaskInputs.quoted(current.title()) + ".", false);
            if (current.status() != TaskStatus.DONE) {
                workload.onAssignmentsChanged(c, current.projectId());
            }
            return updated;
        });
    }

    /** DELETE /api/tasks/{taskId}. Team lead. For a PENDING suggestion this is a reject (SuggestionService.reject). */
    public void delete(AuthContext ctx, long taskId) {
        Task found = db.withConnection(c -> taskDao.findById(c, taskId).orElseThrow(ApiException::notFound));
        if (found.suggestionStatus() == SuggestionStatus.PENDING) {
            suggestions.reject(ctx, taskId);
            return;
        }
        db.inTransaction(c -> {
            Task task = lock(c, taskId);
            projects.requirePermission(c, ctx, task.projectId(), Permission.MANAGE_TASKS);
            if (task.suggestionStatus() == SuggestionStatus.PENDING) {
                throw ApiException.invalidState("This is a pending suggestion. Reject it instead.");
            }
            boolean countedTowardWorkload = isBoardTaskWithAssignees(task) && task.status() != TaskStatus.DONE;
            // task_activity rows cascade with the task, so the deletion is kept on the sprint's history instead.
            activity.record(c, null, task.sprintId(), ctx.userId(), ActivityType.TASK_DELETED, task.title(), null);
            if (TaskInputs.isBoardTask(task)) {
                notifyUsers(c, ctx, assigneeIds(task), null, NotificationType.TASK_UPDATED,
                        ctx.displayName() + " deleted " + TaskInputs.quoted(task.title()) + ".", false,
                        task.projectId());
            }
            taskDao.delete(c, taskId);
            if (countedTowardWorkload) {
                workload.onAssignmentsChanged(c, task.projectId());
            }
            return null;
        });
    }

    // ---- reading -------------------------------------------------------------

    private Task lock(Connection c, long taskId) {
        return taskDao.findForUpdate(c, taskId).orElseThrow(ApiException::notFound);
    }

    private Task load(Connection c, long taskId) {
        return enrich(c, taskDao.findById(c, taskId).orElseThrow(ApiException::notFound));
    }

    private List<Task> enrichAll(Connection c, List<Task> tasks) {
        List<Task> out = new ArrayList<>(tasks.size());
        for (Task task : tasks) {
            out.add(enrich(c, task));
        }
        return out;
    }

    /** overdue and lateRisk as of today on the injected clock. */
    private Task enrich(Connection c, Task t) {
        LocalDate today = LocalDate.now(clock);
        boolean overdue = t.status() != TaskStatus.DONE && t.dueDate() != null && t.dueDate().isBefore(today);
        Task withOverdue = withRisk(t, overdue, t.lateRisk());
        LateRiskStatus risk = TaskInputs.isBoardTask(t) ? lateRisk.detectLateRisk(c, withOverdue, today) : null;
        return withRisk(t, overdue, risk == null ? LateRiskStatus.UNKNOWN : risk);
    }

    /** Pending suggestions are visible to leads and to the member who suggested them; rejected ones to nobody. */
    private void requireVisible(AuthContext ctx, long teamId, Task task) {
        if (task.suggestionStatus() == SuggestionStatus.REJECTED) {
            throw ApiException.notFound();
        }
        if (task.suggestionStatus() == SuggestionStatus.PENDING
                && !Objects.equals(task.suggestedBy(), ctx.userId())
                && !permissions.has(ctx, Permission.MANAGE_TASKS, teamId)) {
            throw ApiException.notFound();
        }
    }

    // ---- checks --------------------------------------------------------------

    private static void requireBody(Object req) {
        if (req == null) {
            throw ApiException.badRequest("A request body is required.");
        }
    }

    private static void requireBoardTask(Task task) {
        if (!TaskInputs.isBoardTask(task)) {
            throw ApiException.invalidState("This is a suggestion. Approve it before changing it.");
        }
    }

    private void requireVersion(Connection c, Task current, int submittedVersion) {
        if (current.version() != submittedVersion) {
            throw ApiException.versionConflict(enrich(c, current));
        }
    }

    /** Non-null list, no duplicates, all team members, and either no percents or all percents totalling 100. */
    private List<AssigneeInput> validateAssignees(Connection c, long teamId, List<AssigneeInput> input) {
        if (input == null) {
            throw ApiException.validation("assignees", "Assignees are required (send an empty list to unassign everyone).");
        }
        Set<Long> ids = new HashSet<>();
        for (AssigneeInput a : input) {
            if (a == null || !ids.add(a.userId())) {
                throw ApiException.validation("assignees", "Each person can only be assigned once.");
            }
        }
        if (!taskDao.findTeamMemberIds(c, teamId, ids).containsAll(ids)) {
            throw ApiException.validation("assignees", "Every assignee must be a member of this team.");
        }

        long withPercent = input.stream().filter(a -> a.allocationPercent() != null).count();
        if (withPercent == 0) {
            return List.copyOf(input);
        }
        if (withPercent != input.size()) {
            throw ApiException.validation("allocationPercent", "Give every assignee a percentage, or none of them.");
        }
        BigDecimal total = BigDecimal.ZERO;
        for (AssigneeInput a : input) {
            BigDecimal p = a.allocationPercent();
            if (p.signum() <= 0 || p.compareTo(HUNDRED) > 0 || p.stripTrailingZeros().scale() > 2) {
                throw ApiException.validation("allocationPercent",
                        "Each percentage must be more than 0 and at most 100, with up to 2 decimals.");
            }
            total = total.add(p);
        }
        if (total.compareTo(HUNDRED) != 0) {
            throw ApiException.validation("allocationPercent",
                    "Percentages must add up to 100 (they add up to " + total.stripTrailingZeros().toPlainString() + ").");
        }
        return List.copyOf(input);
    }

    // ---- history and notifications ------------------------------------------

    /** One activity row per changed field; returns the changed field names for the notification. */
    private List<String> recordEdits(Connection c, AuthContext ctx, Task before, Task after) {
        Map<String, String[]> fields = new LinkedHashMap<>();
        if (!before.title().equals(after.title())) {
            fields.put("title", new String[]{before.title(), after.title()});
        }
        if (!Objects.equals(before.description(), after.description())) {
            fields.put("description", new String[]{
                    TaskInputs.preview(before.description(), ACTIVITY_PREVIEW),
                    TaskInputs.preview(after.description(), ACTIVITY_PREVIEW)});
        }
        if (!Objects.equals(before.dueDate(), after.dueDate())) {
            fields.put("due date", new String[]{str(before.dueDate()), str(after.dueDate())});
        }
        if (before.effort() != after.effort()) {
            fields.put("effort", new String[]{before.effort().name(), after.effort().name()});
        }
        List<String> changed = new ArrayList<>(fields.keySet());
        fields.forEach((field, values) -> activity.record(c, before.taskId(), null, ctx.userId(),
                ActivityType.TASK_EDITED, field + ": " + nullToNone(values[0]), field + ": " + nullToNone(values[1])));

        if (!Objects.equals(before.sprintId(), after.sprintId())) {
            ActivityType type = after.sprintId() == null
                    ? ActivityType.TASK_RETURNED_TO_BACKLOG : ActivityType.TASK_MOVED_TO_SPRINT;
            activity.record(c, before.taskId(), after.sprintId(), ctx.userId(), type,
                    TaskInputs.sprintName(taskDao, c, before.sprintId()), TaskInputs.sprintName(taskDao, c, after.sprintId()));
            changed.add("sprint");
        }
        return changed;
    }

    private void notifyAssignees(Connection c, AuthContext ctx, Task task, NotificationType type, String message,
                                 boolean alsoEmail) {
        notifyUsers(c, ctx, assigneeIds(task), task, type, message, alsoEmail);
    }

    private void notifyUsers(Connection c, AuthContext ctx, Set<Long> userIds, Task task, NotificationType type,
                             String message, boolean alsoEmail) {
        notifyUsers(c, ctx, userIds, task == null ? null : task.taskId(), type, message, alsoEmail,
                task == null ? null : task.projectId());
    }

    /** Never notifies the person who made the change. */
    private void notifyUsers(Connection c, AuthContext ctx, Set<Long> userIds, Long taskId, NotificationType type,
                             String message, boolean alsoEmail, Long projectId) {
        List<Long> recipients = userIds.stream().filter(id -> id != ctx.userId()).sorted().toList();
        if (!recipients.isEmpty()) {
            notifications.notify(c, new NotificationRequest(recipients, type, projectId, taskId, message, alsoEmail));
        }
    }

    // ---- small helpers -------------------------------------------------------

    private static boolean isBoardTaskWithAssignees(Task task) {
        return TaskInputs.isBoardTask(task) && !task.assignees().isEmpty();
    }

    private static Set<Long> assigneeIds(Task task) {
        return task.assignees().stream().map(Assignee::userId).collect(Collectors.toCollection(HashSet::new));
    }

    private static Set<Long> minus(Set<Long> a, Set<Long> b) {
        Set<Long> out = new HashSet<>(a);
        out.removeAll(b);
        return out;
    }

    private static boolean sameAssignments(List<Assignee> current, List<AssigneeInput> next) {
        if (current.size() != next.size()) {
            return false;
        }
        Map<Long, BigDecimal> now = new HashMap<>();
        current.forEach(a -> now.put(a.userId(), a.allocationPercent()));
        for (AssigneeInput a : next) {
            if (!now.containsKey(a.userId()) || !samePercent(now.get(a.userId()), a.allocationPercent())) {
                return false;
            }
        }
        return true;
    }

    private static boolean samePercent(BigDecimal a, BigDecimal b) {
        return a == null ? b == null : b != null && a.compareTo(b) == 0;
    }

    /** "Alex Smith 60%, Jordan Lee 40%" or "Nobody". */
    private static String describe(List<Assignee> assignees) {
        if (assignees.isEmpty()) {
            return "Nobody";
        }
        return assignees.stream()
                .map(a -> a.allocationPercent() == null ? a.displayName()
                        : a.displayName() + " " + a.allocationPercent().stripTrailingZeros().toPlainString() + "%")
                .collect(Collectors.joining(", "));
    }

    private static String label(TaskStatus status) {
        return switch (status) {
            case NOT_STARTED -> "Not started";
            case IN_PROGRESS -> "In progress";
            case BLOCKED -> "Blocked";
            case DONE -> "Done";
        };
    }

    private static String str(Object value) {
        return value == null ? null : value.toString();
    }

    private static String nullToNone(String value) {
        return value == null ? "none" : value;
    }

    private static Task copy(Task t, Long sprintId, String title, String description, LocalDate dueDate,
                             EffortLevel effort) {
        return new Task(t.taskId(), t.projectId(), sprintId, title, description, dueDate, effort, t.status(),
                t.suggestionStatus(), t.suggestedBy(), t.createdBy(), t.createdAt(), t.updatedAt(), t.version(),
                t.assignees(), t.overdue(), t.lateRisk());
    }

    private static Task withRisk(Task t, boolean overdue, LateRiskStatus risk) {
        return new Task(t.taskId(), t.projectId(), t.sprintId(), t.title(), t.description(), t.dueDate(), t.effort(),
                t.status(), t.suggestionStatus(), t.suggestedBy(), t.createdBy(), t.createdAt(), t.updatedAt(),
                t.version(), t.assignees(), overdue, risk);
    }
}
