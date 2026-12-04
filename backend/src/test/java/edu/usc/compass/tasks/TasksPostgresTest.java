package edu.usc.compass.tasks;

import edu.usc.compass.auth.PermissionService;
import edu.usc.compass.auth.model.AuthContext;
import edu.usc.compass.auth.model.SystemRole;
import edu.usc.compass.checkins.dao.CheckinDao;
import edu.usc.compass.common.ApiException;
import edu.usc.compass.common.AppConfig;
import edu.usc.compass.common.ErrorCode;
import edu.usc.compass.common.Page;
import edu.usc.compass.common.PageRequest;
import edu.usc.compass.common.db.Database;
import edu.usc.compass.notifications.EmailQueue;
import edu.usc.compass.notifications.NotificationService;
import edu.usc.compass.notifications.dao.EmailQueueDao;
import edu.usc.compass.notifications.dao.NotificationDao;
import edu.usc.compass.projects.ProjectService;
import edu.usc.compass.projects.dao.ProjectDao;
import edu.usc.compass.tasks.TaskDtos.AddCommentRequest;
import edu.usc.compass.tasks.TaskDtos.ApproveSuggestionRequest;
import edu.usc.compass.tasks.TaskDtos.AssigneeInput;
import edu.usc.compass.tasks.TaskDtos.CreateTaskRequest;
import edu.usc.compass.tasks.TaskDtos.ReplaceAssigneesRequest;
import edu.usc.compass.tasks.TaskDtos.SuggestTaskRequest;
import edu.usc.compass.tasks.TaskDtos.TaskFilter;
import edu.usc.compass.tasks.TaskDtos.TaskSort;
import edu.usc.compass.tasks.TaskDtos.UpdateStatusRequest;
import edu.usc.compass.tasks.TaskDtos.UpdateTaskRequest;
import edu.usc.compass.tasks.dao.ActivityDao;
import edu.usc.compass.tasks.dao.CommentDao;
import edu.usc.compass.tasks.dao.TaskDao;
import edu.usc.compass.tasks.model.EffortLevel;
import edu.usc.compass.tasks.model.TaskModels.ActivityType;
import edu.usc.compass.tasks.model.TaskModels.Assignee;
import edu.usc.compass.tasks.model.TaskModels.AssignmentRow;
import edu.usc.compass.tasks.model.TaskModels.Comment;
import edu.usc.compass.tasks.model.TaskModels.SuggestionStatus;
import edu.usc.compass.tasks.model.TaskModels.Task;
import edu.usc.compass.tasks.model.TaskModels.TaskStatus;
import edu.usc.compass.teams.dao.MembershipDao;
import edu.usc.compass.teams.model.TeamRole;
import edu.usc.compass.workload.AlertService;
import edu.usc.compass.workload.LateRiskDetector;
import edu.usc.compass.workload.WorkloadCalculator;
import edu.usc.compass.workload.WorkloadService;
import edu.usc.compass.workload.dao.AlertDao;
import edu.usc.compass.workload.dao.WorkloadDao;
import edu.usc.compass.workload.model.WorkloadModels.LateRiskStatus;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.function.Executable;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tasks against a real Postgres with the real schema, seed and the other features' real services
 * (permissions, projects, notifications, workload, late risk), so SQL and cross-feature contracts are exercised.
 * Run with COMPASS_TASKS_TEST_DB_URL=jdbc:postgresql://localhost:5432/db?user=...&password=... (a schema is
 * created and dropped per run).
 *
 * <p>Seed: users 1 admin, 2 Lena Lead (LEAD), 3 Alex Smith, 4 Jordan Lee (members of team 1); project 1 with
 * sprint 1 (ACTIVE) and 2 (PLANNED); tasks 1-3 in sprint 1, task 4 in the backlog. Alex has tasks 1-2.
 */
@EnabledIfEnvironmentVariable(named = "COMPASS_TASKS_TEST_DB_URL", matches = "jdbc:postgresql:.*")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class TasksPostgresTest {

    private static final AuthContext LEAD = user(2, "Lena Lead", Map.of(1L, TeamRole.LEAD));
    private static final AuthContext ALEX = user(3, "Alex Smith", Map.of(1L, TeamRole.MEMBER, 2L, TeamRole.MEMBER));
    private static final AuthContext JORDAN = user(4, "Jordan Lee", Map.of(1L, TeamRole.MEMBER));
    private static final AuthContext OUTSIDER = user(5, "Sam Other", Map.of(2L, TeamRole.LEAD));

    private final String schema = "tasks_test_" + UUID.randomUUID().toString().replace("-", "");
    private final TaskDao taskDao = new TaskDao();
    private final CommentDao commentDao = new CommentDao();
    private final Clock clock = Clock.systemUTC();
    private Database db;
    private String url;
    private String seed;

    private TaskService tasks;
    private SuggestionService suggestions;
    private CommentService comments;
    private ActivityService activity;

    @BeforeAll
    void createSchema() throws Exception {
        url = System.getenv("COMPASS_TASKS_TEST_DB_URL");
        try (var c = DriverManager.getConnection(url); var statement = c.createStatement()) {
            statement.execute("CREATE SCHEMA " + schema);
        }
        String isolatedUrl = url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema;
        db = Database.fromConfig(AppConfig.from(Map.of("SUPABASE_DB_URL", isolatedUrl)));
        Path database = Path.of("..", "database");
        execute(Files.readString(database.resolve("schema.sql")));
        seed = Files.readString(database.resolve("seed.sql"));

        PermissionService permissions = new PermissionService();
        ProjectDao projectDao = new ProjectDao();
        MembershipDao membershipDao = new MembershipDao();
        WorkloadDao workloadDao = new WorkloadDao();
        ProjectService projects = new ProjectService(db, projectDao, permissions);
        NotificationService notifications = new NotificationService(db, new NotificationDao(),
                new EmailQueue(new EmailQueueDao()), projects, "http://localhost:5173");
        AlertService alerts = new AlertService(db, new AlertDao(), projects, notifications, projectDao, membershipDao);
        WorkloadService workload = new WorkloadService(db, workloadDao, taskDao, new WorkloadCalculator(), alerts,
                projects, projectDao, membershipDao);
        LateRiskDetector lateRisk = new LateRiskDetector(new CheckinDao(), workloadDao, taskDao);

        activity = new ActivityService(db, new ActivityDao(), taskDao, projects);
        suggestions = new SuggestionService(db, taskDao, projects, permissions, activity, notifications);
        tasks = new TaskService(db, taskDao, projects, permissions, activity, notifications, workload, lateRisk,
                suggestions, clock);
        comments = new CommentService(db, commentDao, taskDao, membershipDao, projects, permissions,
                new MentionParser(), notifications);
    }

    @AfterAll
    void dropSchema() throws SQLException {
        if (db != null) {
            db.close();
        }
        if (url != null) {
            try (var c = DriverManager.getConnection(url); var statement = c.createStatement()) {
                statement.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
            }
        }
    }

    @BeforeEach
    void reset() {
        execute("TRUNCATE users, email_queue RESTART IDENTITY CASCADE");
        execute(seed);
        execute("""
                INSERT INTO users (email, display_name, activated) VALUES ('sam@usc.edu', 'Sam Other', TRUE);
                INSERT INTO teams (name, created_by) VALUES ('Other team', 5);
                INSERT INTO team_memberships (team_id, user_id, role) VALUES (2, 5, 'LEAD'), (2, 3, 'MEMBER');
                INSERT INTO projects (team_id, name, created_by) VALUES (2, 'Other project', 5);
                INSERT INTO projects (team_id, name, created_by, archived_at) VALUES (2, 'Archived project', 5, now());
                INSERT INTO tasks (project_id, title, effort, created_by, due_date) VALUES
                  (2, 'Other team task', 'MINOR', 5, CURRENT_DATE + 1),
                  (3, 'Archived project task', 'MINOR', 5, CURRENT_DATE + 1);
                INSERT INTO task_assignees (task_id, user_id) VALUES (5, 3), (6, 3);
                """);
    }

    // ---- board -----------------------------------------------------------------------------------------------

    @Test
    void boardFiltersSortsPagesAndHidesSuggestions() {
        suggestions.suggest(ALEX, 1, new SuggestTaskRequest("Pending idea", null, null, EffortLevel.MINOR));
        tasks.create(LEAD, 1, new CreateTaskRequest("100% literal search", "Uses an underscore_name", null,
                EffortLevel.EXTREME, 2L));

        Page<Task> all = tasks.list(JORDAN, 1, filter(), page(1, 25));
        assertEquals(5, all.total(), "suggestions never appear on the board");
        assertEquals(List.of("Set up repository", "Write security test plan", "Implement dashboard",
                "Create user tutorial", "100% literal search"), titles(all), "due date ascending, no date last");

        assertEquals(List.of("Implement dashboard"), titles(tasks.list(JORDAN, 1,
                new TaskFilter(TaskStatus.IN_PROGRESS, null, null, false, false, null, null, false), page(1, 25))));
        assertEquals(List.of("Write security test plan", "Create user tutorial"), titles(tasks.list(JORDAN, 1,
                new TaskFilter(null, 4L, null, false, false, null, null, false), page(1, 25))));
        assertEquals(List.of("Create user tutorial"), titles(tasks.list(JORDAN, 1,
                new TaskFilter(null, null, null, true, false, null, null, false), page(1, 25))));
        assertEquals(List.of("100% literal search"), titles(tasks.list(JORDAN, 1,
                new TaskFilter(null, null, 2L, false, false, null, null, false), page(1, 25))));
        assertEquals(List.of("100% literal search"), titles(tasks.list(JORDAN, 1,
                new TaskFilter(null, null, null, false, false, "0% lit", null, false), page(1, 25))), "% is literal");
        assertEquals(List.of("100% literal search"), titles(tasks.list(JORDAN, 1,
                new TaskFilter(null, null, null, false, false, "SCORE_N", null, false), page(1, 25))),
                "case-insensitive, searches the description, _ is literal");
        assertEquals("100% literal search", titles(tasks.list(JORDAN, 1,
                new TaskFilter(null, null, null, false, false, null, TaskSort.effort, true), page(1, 25))).get(0));
        assertEquals("Create user tutorial", titles(tasks.list(JORDAN, 1,
                new TaskFilter(null, null, null, false, false, null, TaskSort.sprint, false), page(1, 25))).get(4),
                "backlog sorts last by sprint");

        Page<Task> second = tasks.list(JORDAN, 1, filter(), page(2, 2));
        assertEquals(5, second.total());
        assertEquals(List.of("Implement dashboard", "Create user tutorial"), titles(second));

        assertCode(ErrorCode.FORBIDDEN, () -> tasks.list(OUTSIDER, 1, filter(), page(1, 25)));
    }

    @Test
    void overdueAndLateRiskAreComputedOnEveryTask() {
        Task late = tasks.create(LEAD, 1, new CreateTaskRequest("Late", null, LocalDate.now(clock).minusDays(1),
                EffortLevel.MINOR, 1L));
        assertTrue(late.overdue());
        assertEquals(LateRiskStatus.OVERDUE, late.lateRisk());

        Task done = tasks.get(ALEX, 1);
        assertFalse(done.overdue(), "done tasks are never overdue even when the date has passed");
        assertEquals(LateRiskStatus.NO_RISK, done.lateRisk());

        assertEquals(List.of("Late"), titles(tasks.list(ALEX, 1,
                new TaskFilter(null, null, null, false, true, null, null, false), page(1, 25))));
    }

    @Test
    void myTasksSpanTeamsButSkipArchivedProjectsAndOtherPeoplesTasks() {
        Page<Task> mine = tasks.listMine(ALEX, filter(), page(1, 25));
        assertEquals(List.of("Set up repository", "Other team task", "Implement dashboard"), titles(mine));
        assertEquals(3, mine.total());

        execute("DELETE FROM team_memberships WHERE team_id = 2 AND user_id = 3");
        assertEquals(List.of("Set up repository", "Implement dashboard"), titles(tasks.listMine(ALEX, filter(), page(1, 25))),
                "after leaving a team its tasks leave My tasks");
    }

    // ---- create / edit ------------------------------------------------------------------------------------------

    @Test
    void reg12_invalidInputCreatesNothingAndReportsEveryField() {
        long before = count("SELECT count(*) FROM tasks");
        ApiException e = assertThrows(ApiException.class, () -> tasks.create(LEAD, 1,
                new CreateTaskRequest("  ", "x".repeat(5_001), null, null, null)));
        assertEquals(ErrorCode.VALIDATION_FAILED, e.code());
        assertEquals(java.util.Set.of("title", "description", "effort"), e.fields().keySet());

        assertCode(ErrorCode.VALIDATION_FAILED, () -> tasks.create(LEAD, 1,
                new CreateTaskRequest("Wrong sprint", null, null, EffortLevel.MINOR, 999L)));
        execute("UPDATE sprints SET status = 'COMPLETED' WHERE sprint_id = 2");
        assertCode(ErrorCode.VALIDATION_FAILED, () -> tasks.create(LEAD, 1,
                new CreateTaskRequest("Completed sprint", null, null, EffortLevel.MINOR, 2L)));
        assertCode(ErrorCode.FORBIDDEN, () -> tasks.create(ALEX, 1,
                new CreateTaskRequest("Members can't", null, null, EffortLevel.MINOR, null)));
        assertEquals(before, count("SELECT count(*) FROM tasks"));
        assertEquals(0, count("SELECT count(*) FROM task_activity"));

        Task created = tasks.create(LEAD, 1, new CreateTaskRequest("  Trimmed  ", "  ", null, EffortLevel.HIGH, 1L));
        assertEquals("Trimmed", created.title());
        assertEquals(null, created.description());
        assertEquals(TaskStatus.NOT_STARTED, created.status());
        assertEquals(1, count("SELECT count(*) FROM task_activity WHERE activity_type = 'TASK_CREATED'"));
    }

    @Test
    void wb7_staleWriteReturns409WithTheLatestTask() {
        Task task = tasks.get(LEAD, 2);
        Task saved = tasks.update(LEAD, 2, edit("Dashboard v2", task.version()));
        assertEquals(task.version() + 1, saved.version());

        ApiException e = assertThrows(ApiException.class, () -> tasks.update(LEAD, 2, edit("Lost update", task.version())));
        assertEquals(ErrorCode.VERSION_CONFLICT, e.code());
        assertEquals("Dashboard v2", ((Task) e.current()).title(), "409 carries the latest saved task");
        assertCode(ErrorCode.VERSION_CONFLICT, () ->
                tasks.updateStatus(ALEX, 2, new UpdateStatusRequest(TaskStatus.DONE, task.version())));
        assertCode(ErrorCode.VERSION_CONFLICT, () ->
                tasks.replaceAssignees(LEAD, 2, new ReplaceAssigneesRequest(List.of(), task.version())));
        assertEquals("Dashboard v2", tasks.get(LEAD, 2).title());
    }

    @Test
    void reg8_unchangedEditWritesNothing() {
        Task task = tasks.get(LEAD, 2);
        Task same = tasks.update(LEAD, 2, new UpdateTaskRequest(task.title(), task.description(), task.dueDate(),
                task.effort(), task.sprintId(), null, null, task.version()));
        assertEquals(task.version(), same.version());
        assertEquals(0, count("SELECT count(*) FROM task_activity"));
        assertEquals(0, count("SELECT count(*) FROM notifications"));
    }

    @Test
    void editRecordsEachFieldNotifiesAssigneesAndCanClearValues() {
        Task task = tasks.get(LEAD, 2);
        Task edited = tasks.update(LEAD, 2, new UpdateTaskRequest("Dashboard", "Charts", null, EffortLevel.EXTREME,
                null, null, true, task.version()));
        assertEquals(null, edited.dueDate());
        assertEquals(EffortLevel.EXTREME, edited.effort());
        assertEquals(List.of("title: Implement dashboard", "description: none", "due date: " + task.dueDate(),
                "effort: HIGH"), strings("SELECT old_value FROM task_activity WHERE activity_type = 'TASK_EDITED' ORDER BY activity_id"));
        assertEquals(List.of("3:TASK_UPDATED"), notifications());

        Task backlog = tasks.update(LEAD, 2, new UpdateTaskRequest(null, "", null, null, null, true, null,
                edited.version()));
        assertEquals(null, backlog.sprintId());
        assertEquals(null, backlog.description());
        assertEquals(List.of("Sprint 1>Backlog"), strings(
                "SELECT old_value || '>' || new_value FROM task_activity WHERE activity_type = 'TASK_RETURNED_TO_BACKLOG'"));

        assertCode(ErrorCode.FORBIDDEN, () -> tasks.update(ALEX, 2, edit("Nope", backlog.version())));
    }

    // ---- status ---------------------------------------------------------------------------------------------

    @Test
    void onlyAssigneesOrLeadsChangeStatus() {
        Task task = tasks.get(ALEX, 2);
        assertCode(ErrorCode.FORBIDDEN, () -> tasks.updateStatus(JORDAN, 2, new UpdateStatusRequest(TaskStatus.DONE, task.version())));
        assertCode(ErrorCode.FORBIDDEN, () -> tasks.updateStatus(OUTSIDER, 2, new UpdateStatusRequest(TaskStatus.DONE, task.version())));

        Task done = tasks.updateStatus(ALEX, 2, new UpdateStatusRequest(TaskStatus.DONE, task.version()));
        assertEquals(TaskStatus.DONE, done.status());
        assertEquals(List.of("IN_PROGRESS>DONE"), strings(
                "SELECT old_value || '>' || new_value FROM task_activity WHERE activity_type = 'STATUS_CHANGED'"));
        assertEquals(List.of("2:TASK_COMPLETED"), notifications(), "finishing a task tells the leads");
        assertTrue(db.withConnection(c -> taskDao.findLastStatusChangeBy(c, 1, 3)).isPresent());
        assertTrue(db.withConnection(c -> taskDao.findActiveAssignments(c, 1)).stream().noneMatch(a -> a.taskId() == 2),
                "done tasks leave the workload");

        Task reopened = tasks.updateStatus(LEAD, 2, new UpdateStatusRequest(TaskStatus.BLOCKED, done.version()));
        assertEquals(TaskStatus.BLOCKED, reopened.status());
        assertEquals(List.of("2:TASK_COMPLETED", "3:TASK_STATUS_CHANGED"), notifications(),
                "the lead's change notifies Alex, not the actor");
        assertEquals(reopened.version(), tasks.updateStatus(ALEX, 2,
                new UpdateStatusRequest(TaskStatus.BLOCKED, reopened.version())).version(), "same status is a no-op");
    }

    // ---- assignees ------------------------------------------------------------------------------------------

    @Test
    void assigneesMustBeMembersWithPercentsTotallingOneHundred() {
        int v = tasks.get(LEAD, 3).version();
        assertCode(ErrorCode.VALIDATION_FAILED, () -> assign(v, a(5, null)));
        assertCode(ErrorCode.VALIDATION_FAILED, () -> assign(v, a(3, null), a(3, null)));
        assertCode(ErrorCode.VALIDATION_FAILED, () -> assign(v, a(3, "60"), a(4, null)));
        assertCode(ErrorCode.VALIDATION_FAILED, () -> assign(v, a(3, "60"), a(4, "30")));
        assertCode(ErrorCode.VALIDATION_FAILED, () -> assign(v, a(3, "100.001"), a(4, "0")));
        assertCode(ErrorCode.FORBIDDEN, () -> tasks.replaceAssignees(ALEX, 3, new ReplaceAssigneesRequest(List.of(), v)));
        assertEquals(List.of(4L), ids(tasks.get(LEAD, 3)));

        Task split = assign(v, a(4, "40"), a(3, "60.00"));
        assertEquals(List.of(3L, 4L), ids(split), "largest share first");
        assertEquals(0, new BigDecimal("60").compareTo(split.assignees().get(0).allocationPercent()));
        assertEquals(List.of("3:TASK_ASSIGNED"), notifications());
        assertEquals(List.of("Jordan Lee>Alex Smith 60%, Jordan Lee 40%"), strings(
                "SELECT old_value || '>' || new_value FROM task_activity WHERE activity_type = 'ASSIGNEES_CHANGED'"));

        List<AssignmentRow> rows = db.withConnection(c -> taskDao.findActiveAssignments(c, 1)).stream()
                .filter(r -> r.taskId() == 3).toList();
        assertEquals(2, rows.size());
        assertTrue(rows.stream().allMatch(r -> r.assigneeCount() == 2));

        assertEquals(split.version(), assign(split.version(), a(3, "60"), a(4, "40")).version(), "same split is a no-op");
        Task jordanOnly = assign(split.version(), a(4, null));
        assertEquals(List.of(4L), ids(jordanOnly));
        assertTrue(notifications().contains("3:TASK_UNASSIGNED"));
    }

    // ---- suggestions -----------------------------------------------------------------------------------------

    @Test
    void reg10_approvingCreatesExactlyOneTaskEvenUnderConcurrentClicks() throws Exception {
        Task suggestion = suggestions.suggest(ALEX, 1, new SuggestTaskRequest("Add dark mode", "Please", null, EffortLevel.MODERATE));
        assertEquals(SuggestionStatus.PENDING, suggestion.suggestionStatus());
        assertEquals(List.of("2:SUGGESTION_SUBMITTED"), notifications(), "leads hear about suggestions");

        assertEquals(1, suggestions.listPending(LEAD, 1, page(1, 25)).total());
        assertEquals(1, suggestions.listPending(ALEX, 1, page(1, 25)).total(), "members see their own");
        assertEquals(0, suggestions.listPending(JORDAN, 1, page(1, 25)).total(), "but not other people's");
        assertCode(ErrorCode.NOT_FOUND, () -> tasks.get(JORDAN, suggestion.taskId()));
        assertNotNull(tasks.get(ALEX, suggestion.taskId()));
        assertCode(ErrorCode.INVALID_STATE, () -> tasks.updateStatus(LEAD, suggestion.taskId(),
                new UpdateStatusRequest(TaskStatus.DONE, suggestion.version())));
        assertCode(ErrorCode.FORBIDDEN, () -> suggestions.approve(ALEX, suggestion.taskId(), approve(suggestion.version())));

        long boardBefore = tasks.list(LEAD, 1, filter(), page(1, 25)).total();
        List<Callable<Object>> clicks = Collections.nCopies(4, () -> suggestions.approve(LEAD, suggestion.taskId(),
                new ApproveSuggestionRequest(null, null, null, null, 1L, suggestion.version())));
        List<Object> outcomes = race(clicks);
        assertEquals(1, outcomes.stream().filter(o -> o instanceof Task).count(), "exactly one approval wins");
        assertTrue(outcomes.stream().filter(o -> !(o instanceof Task))
                .allMatch(o -> o == ErrorCode.INVALID_STATE), "the rest are told it was already approved");

        assertEquals(boardBefore + 1, tasks.list(LEAD, 1, filter(), page(1, 25)).total());
        Task approved = tasks.get(JORDAN, suggestion.taskId());
        assertEquals(SuggestionStatus.APPROVED, approved.suggestionStatus());
        assertEquals(1L, approved.sprintId());
        assertEquals(1, count("SELECT count(*) FROM task_activity WHERE activity_type = 'SUGGESTION_APPROVED'"));
        assertTrue(notifications().contains("3:SUGGESTION_APPROVED"));
        assertEquals(0, suggestions.listPending(LEAD, 1, page(1, 25)).total());
    }

    @Test
    void reg9_rejectingCreatesNoTaskAndIsRecordedOnce() {
        Task suggestion = suggestions.suggest(ALEX, 1, new SuggestTaskRequest("Rewrite in Rust", null, null, EffortLevel.EXTREME));
        long boardBefore = tasks.list(LEAD, 1, filter(), page(1, 25)).total();

        assertCode(ErrorCode.FORBIDDEN, () -> tasks.delete(ALEX, suggestion.taskId()));
        tasks.delete(LEAD, suggestion.taskId());
        assertCode(ErrorCode.INVALID_STATE, () -> suggestions.reject(LEAD, suggestion.taskId()));
        assertCode(ErrorCode.INVALID_STATE, () -> suggestions.approve(LEAD, suggestion.taskId(), approve(suggestion.version())));

        assertEquals(boardBefore, tasks.list(LEAD, 1, filter(), page(1, 25)).total());
        assertCode(ErrorCode.NOT_FOUND, () -> tasks.get(ALEX, suggestion.taskId()));
        assertEquals(1, count("SELECT count(*) FROM task_activity WHERE activity_type = 'SUGGESTION_REJECTED'"));
        assertTrue(notifications().contains("3:SUGGESTION_REJECTED"));
        assertEquals(0, db.withConnection(c -> taskDao.findActiveAssignments(c, 1)).stream()
                .filter(r -> r.taskId() == suggestion.taskId()).count());
    }

    // ---- comments --------------------------------------------------------------------------------------------

    @Test
    void mentionsNotifyEachMentionedMemberOnce() {
        Comment comment = comments.add(LEAD, 2, new AddCommentRequest(
                "@AlexSmith please sync with @jordanlee. cc @alexsmith again, @LenaLead, @Nobody and lead@usc.edu"));
        assertEquals("Lena Lead", comment.authorName());
        assertEquals(List.of("3:MENTION", "4:MENTION"), notifications(), "once each; never the author or unknown names");

        String emoji = "🚀".repeat(2_000);
        assertEquals(emoji, comments.add(ALEX, 2, new AddCommentRequest(emoji)).commentText(), "emoji count as one");
        assertCode(ErrorCode.VALIDATION_FAILED, () -> comments.add(ALEX, 2, new AddCommentRequest("x".repeat(2_001))));
        assertCode(ErrorCode.VALIDATION_FAILED, () -> comments.add(ALEX, 2, new AddCommentRequest("   ")));
        assertCode(ErrorCode.FORBIDDEN, () -> comments.add(OUTSIDER, 2, new AddCommentRequest("hi")));
        assertCode(ErrorCode.NOT_FOUND, () -> comments.add(ALEX, 999, new AddCommentRequest("hi")));

        Page<Comment> page = comments.list(JORDAN, 2, page(1, 25));
        assertEquals(2, page.total());
        assertEquals(comment.commentId(), page.items().get(0).commentId(), "oldest first");
        assertTrue(db.withConnection(c -> commentDao.findLastCommentBy(c, 1, 3)).isPresent());
        assertFalse(db.withConnection(c -> commentDao.findLastCommentBy(c, 1, 4)).isPresent());
    }

    // ---- delete, history and shared queries ----------------------------------------------------------------------

    @Test
    void deleteRemovesTheTaskKeepsSprintHistoryAndNotifiesAssignees() {
        tasks.delete(LEAD, 3);
        assertCode(ErrorCode.NOT_FOUND, () -> tasks.get(LEAD, 3));
        assertEquals(0, count("SELECT count(*) FROM task_assignees WHERE task_id = 3"));
        assertEquals(List.of("Write security test plan"), strings(
                "SELECT old_value FROM task_activity WHERE activity_type = 'TASK_DELETED' AND sprint_id = 1"));
        assertEquals(List.of("4:TASK_UPDATED"), notifications());
        assertCode(ErrorCode.NOT_FOUND, () -> tasks.delete(LEAD, 3));
    }

    @Test
    void activityIsChronologicalAndMembersOnly() {
        Task task = tasks.get(LEAD, 2);
        Task moved = tasks.updateStatus(ALEX, 2, new UpdateStatusRequest(TaskStatus.BLOCKED, task.version()));
        tasks.update(LEAD, 2, edit("Renamed", moved.version()));

        var history = activity.list(JORDAN, 2, page(1, 25));
        assertEquals(2, history.total());
        assertEquals(ActivityType.STATUS_CHANGED, history.items().get(0).activityType());
        assertEquals("Alex Smith", history.items().get(0).actorName());
        assertEquals(ActivityType.TASK_EDITED, history.items().get(1).activityType());
        assertCode(ErrorCode.FORBIDDEN, () -> activity.list(OUTSIDER, 2, page(1, 25)));
        assertCode(ErrorCode.NOT_FOUND, () -> activity.list(JORDAN, 999, page(1, 25)));
    }

    @Test
    void sharedQueriesForOtherFeatures() {
        Task pending = suggestions.suggest(ALEX, 1, new SuggestTaskRequest("Idea", null, null, EffortLevel.MINOR));
        execute("UPDATE tasks SET sprint_id = 1 WHERE task_id = " + pending.taskId());

        List<Task> sprint = db.withConnection(c -> taskDao.findBySprint(c, 1));
        assertEquals(List.of(1L, 2L, 3L), sprint.stream().map(Task::taskId).toList(), "suggestions are not sprint work");
        assertEquals(List.of(3L), ids(sprint.get(0)));

        assertEquals(List.of(2L, 4L), db.withConnection(c -> taskDao.findByIds(c, List.of(4L, 2L, 999L)))
                .stream().map(Task::taskId).toList());
        assertEquals(List.of(), db.withConnection(c -> taskDao.findByIds(c, List.of())));

        assertEquals(List.of(3L), db.withConnection(c -> taskDao.findIncompleteAssigned(c, 1, 4,
                LocalDate.now(clock).plusDays(10))).stream().map(Task::taskId).toList());

        int before = tasks.get(LEAD, 3).version();
        db.inTransaction(c -> {
            taskDao.moveToSprint(c, 3, 2L);
            return null;
        });
        Task moved = tasks.get(LEAD, 3);
        assertEquals(2L, moved.sprintId());
        assertEquals(before + 1, moved.version(), "moving bumps the version so stale edits get a 409");
        assertEquals(List.of(4L), ids(moved), "assignees survive a move");
    }

    // ---- helpers ---------------------------------------------------------------------------------------------

    private Task assign(int version, AssigneeInput... assignees) {
        return tasks.replaceAssignees(LEAD, 3, new ReplaceAssigneesRequest(List.of(assignees), version));
    }

    private static AssigneeInput a(long userId, String percent) {
        return new AssigneeInput(userId, percent == null ? null : new BigDecimal(percent));
    }

    private static UpdateTaskRequest edit(String title, int version) {
        return new UpdateTaskRequest(title, null, null, null, null, null, null, version);
    }

    private static ApproveSuggestionRequest approve(int version) {
        return new ApproveSuggestionRequest(null, null, null, null, null, version);
    }

    private static TaskFilter filter() {
        return new TaskFilter(null, null, null, false, false, null, null, false);
    }

    private static PageRequest page(int page, int size) {
        return new PageRequest(page, size);
    }

    private static List<String> titles(Page<Task> page) {
        return page.items().stream().map(Task::title).toList();
    }

    private static List<Long> ids(Task task) {
        return task.assignees().stream().map(Assignee::userId).toList();
    }

    /** "userId:TYPE" for every in-app task notification (workload alerts are Liv's side effect), stable order. */
    private List<String> notifications() {
        return strings("SELECT user_id || ':' || notif_type FROM notifications WHERE notif_type <> 'WORKLOAD_ALERT' "
                + "ORDER BY user_id, notif_type");
    }

    /** Runs the calls at the same moment; returns each result or the ApiException code it failed with. */
    private static List<Object> race(List<Callable<Object>> calls) throws Exception {
        CyclicBarrier start = new CyclicBarrier(calls.size());
        ExecutorService pool = Executors.newFixedThreadPool(calls.size());
        try {
            List<Future<Object>> futures = new ArrayList<>();
            for (Callable<Object> call : calls) {
                futures.add(pool.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    try {
                        return call.call();
                    } catch (ApiException e) {
                        return e.code();
                    }
                }));
            }
            List<Object> out = new ArrayList<>();
            for (Future<Object> f : futures) {
                out.add(f.get(20, TimeUnit.SECONDS));
            }
            return out;
        } finally {
            pool.shutdownNow();
        }
    }

    private static void assertCode(ErrorCode expected, Executable call) {
        assertEquals(expected, assertThrows(ApiException.class, call).code());
    }

    private static AuthContext user(long id, String name, Map<Long, TeamRole> roles) {
        return new AuthContext(id, "user" + id + "@usc.edu", name, SystemRole.USER, roles);
    }

    private long count(String sql) {
        return db.withConnection(c -> {
            try (var st = c.createStatement(); var rs = st.executeQuery(sql)) {
                rs.next();
                return rs.getLong(1);
            }
        });
    }

    private List<String> strings(String sql) {
        return db.withConnection(c -> {
            List<String> out = new ArrayList<>();
            try (var st = c.createStatement(); var rs = st.executeQuery(sql)) {
                while (rs.next()) {
                    out.add(rs.getString(1));
                }
            }
            return out;
        });
    }

    private void execute(String sql) {
        db.withConnection(c -> {
            try (var st = c.createStatement()) {
                st.execute(sql);
            }
            return null;
        });
    }
}
