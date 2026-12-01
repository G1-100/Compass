package edu.usc.compass.tasks;

import edu.usc.compass.auth.Permission;
import edu.usc.compass.auth.PermissionService;
import edu.usc.compass.auth.model.AuthContext;
import edu.usc.compass.auth.model.SystemRole;
import edu.usc.compass.common.ApiException;
import edu.usc.compass.common.ErrorCode;
import edu.usc.compass.common.db.Database;
import edu.usc.compass.notifications.NotificationService;
import edu.usc.compass.notifications.model.NotificationModels.NotificationRequest;
import edu.usc.compass.notifications.model.NotificationModels.NotificationType;
import edu.usc.compass.projects.ProjectService;
import edu.usc.compass.sprints.TestSupport;
import edu.usc.compass.tasks.TaskDtos.AddCommentRequest;
import edu.usc.compass.tasks.TaskDtos.ApproveSuggestionRequest;
import edu.usc.compass.tasks.TaskDtos.CreateTaskRequest;
import edu.usc.compass.tasks.TaskDtos.UpdateTaskRequest;
import edu.usc.compass.tasks.dao.CommentDao;
import edu.usc.compass.tasks.dao.TaskDao;
import edu.usc.compass.tasks.model.EffortLevel;
import edu.usc.compass.tasks.model.TaskModels.ActivityType;
import edu.usc.compass.tasks.model.TaskModels.Assignee;
import edu.usc.compass.tasks.model.TaskModels.Comment;
import edu.usc.compass.tasks.model.TaskModels.SuggestionStatus;
import edu.usc.compass.tasks.model.TaskModels.Task;
import edu.usc.compass.tasks.model.TaskModels.TaskStatus;
import edu.usc.compass.teams.dao.MembershipDao;
import edu.usc.compass.teams.model.TeamModels.Membership;
import edu.usc.compass.teams.model.TeamRole;
import edu.usc.compass.workload.LateRiskDetector;
import edu.usc.compass.workload.WorkloadService;
import edu.usc.compass.workload.model.WorkloadModels.LateRiskStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.sql.Connection;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Testing Plan cases for tasks, suggestions and comments, as fast unit tests (no database).
 * TasksPostgresTest runs the same behaviors end to end against Postgres. Owner: Adam.
 */
class TasksTestPlan {

    private static final long PROJECT = 1L;
    private static final long TEAM = 1L;
    private static final AuthContext LEAD = user(2, "Lena Lead", TeamRole.LEAD);
    private static final AuthContext ALEX = user(3, "Alex Smith", TeamRole.MEMBER);
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-30T12:00:00Z"), ZoneOffset.UTC);

    private Connection conn;
    private TaskDao taskDao;
    private ActivityService activity;
    private NotificationService notifications;
    private WorkloadService workload;
    private MembershipDao membershipDao;
    private CommentDao commentDao;
    private SuggestionService suggestions;
    private TaskService tasks;
    private CommentService comments;

    @BeforeEach
    void setUp() throws Exception {
        conn = mock(Connection.class);
        Database db = TestSupport.transactionalDatabase(conn);
        taskDao = mock(TaskDao.class);
        activity = mock(ActivityService.class);
        notifications = mock(NotificationService.class);
        workload = mock(WorkloadService.class);
        membershipDao = mock(MembershipDao.class);
        commentDao = mock(CommentDao.class);
        LateRiskDetector lateRisk = mock(LateRiskDetector.class);
        when(lateRisk.detectLateRisk(any(), any(), any())).thenReturn(LateRiskStatus.NO_IMMEDIATE_RISK);

        // Real permission rules; the project's team is looked up as in ProjectService.requirePermission.
        PermissionService permissions = new PermissionService();
        ProjectService projects = mock(ProjectService.class);
        when(projects.requirePermission(any(), any(), anyLong(), any())).thenAnswer(call -> {
            permissions.require(call.getArgument(1), call.<Permission>getArgument(3), TEAM);
            return TEAM;
        });

        suggestions = new SuggestionService(db, taskDao, projects, permissions, activity, notifications);
        tasks = new TaskService(db, taskDao, projects, permissions, activity, notifications, workload, lateRisk,
                suggestions, CLOCK);
        comments = new CommentService(db, commentDao, taskDao, membershipDao, projects, permissions,
                new MentionParser(), notifications);
    }

    @Test
    void wb7_staleTaskWriteReturns409() throws Exception {
        Task current = task(10, 4, null);
        when(taskDao.findForUpdate(conn, 10)).thenReturn(Optional.of(current));

        ApiException e = assertThrows(ApiException.class,
                () -> tasks.update(LEAD, 10, new UpdateTaskRequest("Mine", null, null, null, null, null, null, 3)));

        assertEquals(ErrorCode.VERSION_CONFLICT, e.code());
        assertEquals(4, ((Task) e.current()).version(), "the 409 carries the latest saved task");
        verify(taskDao, never()).update(any(), any(), anyInt());
        verifyNoInteractions(activity, notifications, workload);
        verify(conn).rollback();
    }

    @Test
    void reg8_cancelingEditLeavesTaskUnchanged() {
        Task current = task(10, 4, null);
        when(taskDao.findForUpdate(conn, 10)).thenReturn(Optional.of(current));

        // Cancel in the UI sends nothing; re-saving the same values must not touch the row either.
        Task result = tasks.update(LEAD, 10, new UpdateTaskRequest(current.title(), current.description(),
                current.dueDate(), current.effort(), current.sprintId(), null, null, 4));

        assertEquals(4, result.version());
        verify(taskDao, never()).update(any(), any(), anyInt());
        verifyNoInteractions(activity, notifications, workload);
    }

    @Test
    void reg9_rejectingSuggestionCreatesNoTask() {
        Task pending = task(20, 1, SuggestionStatus.PENDING);
        when(taskDao.findById(conn, 20)).thenReturn(Optional.of(pending));
        when(taskDao.findForUpdate(conn, 20)).thenReturn(Optional.of(pending));

        tasks.delete(LEAD, 20);

        verify(taskDao).setSuggestionStatus(conn, 20, SuggestionStatus.REJECTED);
        verify(taskDao, never()).delete(any(), anyLong());
        verify(taskDao, never()).insert(any(), anyLong(), any(), any(), any(), any(), any(), any(), any(), anyLong());
        verify(activity, times(1)).record(eq(conn), eq(20L), any(), eq(2L), eq(ActivityType.SUGGESTION_REJECTED),
                any(), any());
        verify(notifications).notify(eq(conn), any());

        // A second reject (double click) finds it already rejected and records nothing more.
        when(taskDao.findForUpdate(conn, 20)).thenReturn(Optional.of(task(20, 1, SuggestionStatus.REJECTED)));
        assertEquals(ErrorCode.INVALID_STATE,
                assertThrows(ApiException.class, () -> suggestions.reject(LEAD, 20)).code());
        verify(activity, times(1)).record(any(), any(), any(), anyLong(), eq(ActivityType.SUGGESTION_REJECTED),
                any(), any());
    }

    @Test
    void reg10_approvingSuggestionCreatesExactlyOneTask() {
        Task pending = task(30, 1, SuggestionStatus.PENDING);
        when(taskDao.findForUpdate(conn, 30)).thenReturn(Optional.of(pending));
        when(taskDao.update(eq(conn), any(), eq(1))).thenReturn(true);
        when(taskDao.findById(conn, 30)).thenReturn(Optional.of(task(30, 2, SuggestionStatus.APPROVED)));

        Task approved = suggestions.approve(LEAD, 30, new ApproveSuggestionRequest("Edited title", null, null, null, null, 1));
        assertEquals(SuggestionStatus.APPROVED, approved.suggestionStatus());

        // The second click sees APPROVED under the row lock and is refused: still one task, one history entry.
        when(taskDao.findForUpdate(conn, 30)).thenReturn(Optional.of(task(30, 2, SuggestionStatus.APPROVED)));
        assertEquals(ErrorCode.INVALID_STATE, assertThrows(ApiException.class,
                () -> suggestions.approve(LEAD, 30, new ApproveSuggestionRequest(null, null, null, null, null, 1))).code());

        ArgumentCaptor<Task> edited = ArgumentCaptor.forClass(Task.class);
        verify(taskDao, times(1)).update(eq(conn), edited.capture(), eq(1));
        assertEquals("Edited title", edited.getValue().title());
        verify(taskDao, times(1)).setSuggestionStatus(conn, 30, SuggestionStatus.APPROVED);
        verify(taskDao, never()).insert(any(), anyLong(), any(), any(), any(), any(), any(), any(), any(), anyLong());
        verify(activity, times(1)).record(any(), any(), any(), anyLong(), eq(ActivityType.SUGGESTION_APPROVED),
                any(), any());
        assertThrows(ApiException.class, () -> suggestions.approve(ALEX, 30,
                new ApproveSuggestionRequest(null, null, null, null, null, 2)), "members can't approve");
    }

    @Test
    void reg12_invalidInputCreatesNoPartialTask() {
        ApiException e = assertThrows(ApiException.class, () -> tasks.create(LEAD, PROJECT,
                new CreateTaskRequest(" ", "x".repeat(5_001), null, null, null)));

        assertEquals(ErrorCode.VALIDATION_FAILED, e.code());
        assertEquals(java.util.Set.of("title", "description", "effort"), e.fields().keySet());
        verify(taskDao, never()).insert(any(), anyLong(), any(), any(), any(), any(), any(), any(), any(), anyLong());
        verifyNoInteractions(activity, notifications);

        // A sprint from another project is caught before anything is written, too.
        when(taskDao.findSprint(conn, 77)).thenReturn(Optional.of(new TaskDao.SprintRef(77, 99, "Elsewhere", "PLANNED")));
        assertEquals(ErrorCode.VALIDATION_FAILED, assertThrows(ApiException.class, () -> tasks.create(LEAD, PROJECT,
                new CreateTaskRequest("Valid", null, null, EffortLevel.MINOR, 77L))).code());
        verify(taskDao, never()).insert(any(), anyLong(), any(), any(), any(), any(), any(), any(), any(), anyLong());
    }

    @Test
    void mentionsNotifyEachMentionedMemberOnce() throws Exception {
        when(taskDao.findProjectId(conn, 10)).thenReturn(PROJECT);
        when(taskDao.findById(conn, 10)).thenReturn(Optional.of(task(10, 1, null)));
        when(commentDao.insert(eq(conn), eq(10L), eq(2L), any())).thenReturn(500L);
        when(commentDao.findById(conn, 500)).thenReturn(Optional.of(
                new Comment(500, 10, 2L, "Lena Lead", "text", Instant.EPOCH)));
        when(membershipDao.findByTeam(conn, TEAM)).thenReturn(List.of(
                member(2, "Lena Lead"), member(3, "Alex Smith"), member(4, "Jordan Lee")));

        comments.add(LEAD, 10, new AddCommentRequest(
                "@AlexSmith and @alexsmith, ask @JordanLee. Not me @LenaLead, not @Ghost, not jordan@usc.edu"));

        ArgumentCaptor<NotificationRequest> sent = ArgumentCaptor.forClass(NotificationRequest.class);
        verify(notifications, times(1)).notify(eq(conn), sent.capture());
        assertEquals(List.of(3L, 4L), sent.getValue().recipientUserIds());
        assertSame(NotificationType.MENTION, sent.getValue().type());
        assertEquals(10L, sent.getValue().taskId());
    }

    // ---- builders ----------------------------------------------------------------------------------------------

    private static Task task(long id, int version, SuggestionStatus suggestion) {
        return new Task(id, PROJECT, 1L, "Task " + id, "About " + id, LocalDate.of(2026, 12, 10), EffortLevel.MODERATE,
                TaskStatus.NOT_STARTED, suggestion, suggestion == null ? null : 3L, 2L, Instant.EPOCH, Instant.EPOCH,
                version, List.of(new Assignee(3, "Alex Smith", null)), false, LateRiskStatus.UNKNOWN);
    }

    private static Membership member(long userId, String name) {
        return new Membership(userId, TEAM, userId, name, TeamRole.MEMBER, Instant.EPOCH, 1);
    }

    private static AuthContext user(long id, String name, TeamRole role) {
        return new AuthContext(id, "user" + id + "@usc.edu", name, SystemRole.USER, Map.of(TEAM, role));
    }
}
