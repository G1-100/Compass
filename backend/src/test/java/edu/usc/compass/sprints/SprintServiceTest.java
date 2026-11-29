package edu.usc.compass.sprints;

import edu.usc.compass.auth.Permission;
import edu.usc.compass.auth.model.AuthContext;
import edu.usc.compass.common.ApiException;
import edu.usc.compass.common.ErrorCode;
import edu.usc.compass.common.VersionRequest;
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
import edu.usc.compass.tasks.model.TaskModels.TaskStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static edu.usc.compass.sprints.TestSupport.LEAD_ID;
import static edu.usc.compass.sprints.TestSupport.PROJECT_ID;
import static edu.usc.compass.sprints.TestSupport.sprint;
import static edu.usc.compass.sprints.TestSupport.task;
import static edu.usc.compass.sprints.TestSupport.transactionalDatabase;
import static edu.usc.compass.sprints.TestSupport.user;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Unit tests for SprintService with every collaborator mocked. Owner: Siya. */
class SprintServiceTest {

    private static final long SPRINT_ID = 10L;
    private static final long NEXT_SPRINT_ID = 20L;
    private static final LocalDate START = LocalDate.of(2026, 11, 1);
    private static final LocalDate END = LocalDate.of(2026, 11, 14);

    private final AuthContext lead = user(LEAD_ID);

    private Connection conn;
    private SprintDao sprintDao;
    private TaskDao taskDao;
    private ProjectService projects;
    private ActivityService activity;
    private NotificationService notifications;
    private SprintService service;

    @BeforeEach
    void setUp() throws Exception {
        conn = mock(Connection.class);
        sprintDao = mock(SprintDao.class);
        taskDao = mock(TaskDao.class);
        projects = mock(ProjectService.class);
        activity = mock(ActivityService.class);
        notifications = mock(NotificationService.class);
        service = new SprintService(transactionalDatabase(conn), sprintDao, taskDao, projects, activity, notifications);
    }

    // ---- create / update ---------------------------------------------------

    @Test
    void createTrimsTheNameAndRequiresTheSprintPermission() throws Exception {
        Sprint created = sprint(SPRINT_ID, PROJECT_ID, SprintStatus.PLANNED, 1);
        when(sprintDao.insert(any(), eq(PROJECT_ID), eq("Sprint 10"), eq(START), eq(END))).thenReturn(SPRINT_ID);
        when(sprintDao.findById(any(), eq(SPRINT_ID))).thenReturn(Optional.of(created));

        Sprint result = service.create(lead, PROJECT_ID, new CreateSprintRequest("  Sprint 10  ", START, END));

        assertSame(created, result);
        verify(projects).requirePermission(any(), eq(lead), eq(PROJECT_ID), eq(Permission.MANAGE_SPRINTS));
    }

    @Test
    void createRejectsBlankNameAndEndDateThatIsNotAfterStart() throws Exception {
        ApiException e = assertThrows(ApiException.class,
                () -> service.create(lead, PROJECT_ID, new CreateSprintRequest("  ", START, START)));

        assertEquals(ErrorCode.VALIDATION_FAILED, e.code());
        assertTrue(e.fields().containsKey("name"));
        assertTrue(e.fields().containsKey("endDate"));
        verify(sprintDao, never()).insert(any(), anyLong(), any(), any(), any());
    }

    @Test
    void createByANonLeadIsForbiddenAndWritesNothing() throws Exception {
        when(projects.requirePermission(any(), any(), anyLong(), eq(Permission.MANAGE_SPRINTS)))
                .thenThrow(ApiException.forbidden());

        ApiException e = assertThrows(ApiException.class,
                () -> service.create(user(3L), PROJECT_ID, new CreateSprintRequest("Sprint 10", START, END)));

        assertEquals(ErrorCode.FORBIDDEN, e.code());
        verify(sprintDao, never()).insert(any(), anyLong(), any(), any(), any());
    }

    @Test
    void updateWithAStaleVersionReturnsTheLatestSprint() throws Exception {
        Sprint latest = sprint(SPRINT_ID, PROJECT_ID, SprintStatus.PLANNED, 3);
        when(sprintDao.findById(any(), eq(SPRINT_ID))).thenReturn(Optional.of(latest));
        when(sprintDao.update(any(), eq(SPRINT_ID), any(), any(), any(), eq(2))).thenReturn(false);

        ApiException e = assertThrows(ApiException.class,
                () -> service.update(lead, SPRINT_ID, new UpdateSprintRequest("Renamed", null, null, 2)));

        assertEquals(ErrorCode.VERSION_CONFLICT, e.code());
        assertSame(latest, e.current());
    }

    @Test
    void updateKeepsFieldsThatWereNotSent() throws Exception {
        Sprint current = sprint(SPRINT_ID, PROJECT_ID, SprintStatus.PLANNED, 3);
        when(sprintDao.findById(any(), eq(SPRINT_ID))).thenReturn(Optional.of(current));
        when(sprintDao.update(any(), eq(SPRINT_ID), any(), any(), any(), eq(3))).thenReturn(true);
        LocalDate newEnd = LocalDate.of(2026, 11, 20);

        service.update(lead, SPRINT_ID, new UpdateSprintRequest(null, null, newEnd, 3));

        verify(sprintDao).update(any(), eq(SPRINT_ID), eq("Sprint 10"), eq(START), eq(newEnd), eq(3));
    }

    // ---- start / delete ----------------------------------------------------

    @Test
    void startMovesAPlannedSprintToActiveAndRecordsIt() throws Exception {
        givenSprint(sprint(SPRINT_ID, PROJECT_ID, SprintStatus.PLANNED, 1));

        service.start(lead, SPRINT_ID, new VersionRequest(1));

        verify(sprintDao).updateStatus(any(), eq(SPRINT_ID), eq(SprintStatus.ACTIVE), eq(2));
        verify(activity).record(any(), isNull(), eq(SPRINT_ID), eq(LEAD_ID), eq(ActivityType.SPRINT_STARTED), any(), any());
    }

    @Test
    void startRejectsASprintThatIsNotPlanned() throws Exception {
        givenSprint(sprint(SPRINT_ID, PROJECT_ID, SprintStatus.ACTIVE, 2));

        ApiException e = assertThrows(ApiException.class, () -> service.start(lead, SPRINT_ID, new VersionRequest(2)));

        assertEquals(ErrorCode.INVALID_STATE, e.code());
        verify(sprintDao, never()).updateStatus(any(), anyLong(), any(), anyInt());
    }

    @Test
    void startWithAStaleVersionIsAConflict() throws Exception {
        givenSprint(sprint(SPRINT_ID, PROJECT_ID, SprintStatus.PLANNED, 2));

        ApiException e = assertThrows(ApiException.class, () -> service.start(lead, SPRINT_ID, new VersionRequest(1)));

        assertEquals(ErrorCode.VERSION_CONFLICT, e.code());
        verify(sprintDao, never()).updateStatus(any(), anyLong(), any(), anyInt());
    }

    @Test
    void deletingAPlannedSprintReturnsItsTasksToTheBacklog() throws Exception {
        givenSprint(sprint(SPRINT_ID, PROJECT_ID, SprintStatus.PLANNED, 1));
        when(taskDao.findBySprint(any(), eq(SPRINT_ID))).thenReturn(List.of(
                task(1L, SPRINT_ID, TaskStatus.NOT_STARTED), task(2L, SPRINT_ID, TaskStatus.NOT_STARTED)));

        service.delete(lead, SPRINT_ID);

        verify(taskDao).moveToSprint(any(), eq(1L), isNull());
        verify(taskDao).moveToSprint(any(), eq(2L), isNull());
        verify(sprintDao).delete(any(), eq(SPRINT_ID));
    }

    @Test
    void deleteRejectsASprintThatHasStarted() throws Exception {
        givenSprint(sprint(SPRINT_ID, PROJECT_ID, SprintStatus.ACTIVE, 2));

        ApiException e = assertThrows(ApiException.class, () -> service.delete(lead, SPRINT_ID));

        assertEquals(ErrorCode.INVALID_STATE, e.code());
        verify(sprintDao, never()).delete(any(), anyLong());
        verify(taskDao, never()).moveToSprint(any(), anyLong(), any());
    }

    // ---- completeSprint: rejected requests change nothing ------------------

    @Test
    void completeWithAStaleVersionMovesNothing() throws Exception {
        givenSprint(sprint(SPRINT_ID, PROJECT_ID, SprintStatus.ACTIVE, 4));

        ApiException e = assertThrows(ApiException.class,
                () -> service.completeSprint(lead, SPRINT_ID, new CompleteSprintRequest(null, 3)));

        assertEquals(ErrorCode.VERSION_CONFLICT, e.code());
        verifyNothingChanged();
    }

    @Test
    void completingAnAlreadyCompletedSprintIsRejected() throws Exception {
        givenSprint(sprint(SPRINT_ID, PROJECT_ID, SprintStatus.COMPLETED, 5));

        ApiException e = assertThrows(ApiException.class,
                () -> service.completeSprint(lead, SPRINT_ID, new CompleteSprintRequest(null, 5)));

        assertEquals(ErrorCode.INVALID_STATE, e.code());
        verifyNothingChanged();
    }

    @Test
    void completeByANonLeadIsForbidden() throws Exception {
        givenSprint(sprint(SPRINT_ID, PROJECT_ID, SprintStatus.ACTIVE, 4));
        when(projects.requirePermission(any(), any(), anyLong(), eq(Permission.MANAGE_SPRINTS)))
                .thenThrow(ApiException.forbidden());

        ApiException e = assertThrows(ApiException.class,
                () -> service.completeSprint(user(3L), SPRINT_ID, new CompleteSprintRequest(null, 4)));

        assertEquals(ErrorCode.FORBIDDEN, e.code());
        verifyNothingChanged();
    }

    @Test
    void completeRejectsATargetFromAnotherProject() throws Exception {
        givenSprint(sprint(SPRINT_ID, PROJECT_ID, SprintStatus.ACTIVE, 4));
        givenSprint(sprint(NEXT_SPRINT_ID, PROJECT_ID + 1, SprintStatus.PLANNED, 1));

        ApiException e = assertThrows(ApiException.class,
                () -> service.completeSprint(lead, SPRINT_ID, new CompleteSprintRequest(NEXT_SPRINT_ID, 4)));

        assertEquals(ErrorCode.VALIDATION_FAILED, e.code());
        assertTrue(e.fields().containsKey("targetSprintId"));
        verifyNothingChanged();
    }

    @Test
    void completeRejectsATargetThatDoesNotExistOrIsTheSprintItself() throws Exception {
        givenSprint(sprint(SPRINT_ID, PROJECT_ID, SprintStatus.ACTIVE, 4));
        when(sprintDao.findById(any(), eq(99L))).thenReturn(Optional.empty());

        ApiException missing = assertThrows(ApiException.class,
                () -> service.completeSprint(lead, SPRINT_ID, new CompleteSprintRequest(99L, 4)));
        ApiException itself = assertThrows(ApiException.class,
                () -> service.completeSprint(lead, SPRINT_ID, new CompleteSprintRequest(SPRINT_ID, 4)));

        assertEquals(ErrorCode.VALIDATION_FAILED, missing.code());
        assertEquals(ErrorCode.VALIDATION_FAILED, itself.code());
        verifyNothingChanged();
    }

    @Test
    void completeRejectsATargetThatIsNotPlanned() throws Exception {
        givenSprint(sprint(SPRINT_ID, PROJECT_ID, SprintStatus.ACTIVE, 4));
        givenSprint(sprint(NEXT_SPRINT_ID, PROJECT_ID, SprintStatus.ACTIVE, 2));

        ApiException e = assertThrows(ApiException.class,
                () -> service.completeSprint(lead, SPRINT_ID, new CompleteSprintRequest(NEXT_SPRINT_ID, 4)));

        assertEquals(ErrorCode.INVALID_STATE, e.code());
        verifyNothingChanged();
    }

    // ---- completeSprint: successful completion -----------------------------

    @Test
    void completingAnEmptySprintOnlyMarksItCompleted() throws Exception {
        givenSprint(sprint(SPRINT_ID, PROJECT_ID, SprintStatus.ACTIVE, 4));
        when(taskDao.findBySprint(any(), eq(SPRINT_ID))).thenReturn(List.of());

        SprintCompletionResult result = service.completeSprint(lead, SPRINT_ID, new CompleteSprintRequest(null, 4));

        verify(sprintDao).updateStatus(any(), eq(SPRINT_ID), eq(SprintStatus.COMPLETED), eq(5));
        verify(taskDao, never()).moveToSprint(any(), anyLong(), any());
        verifyNoInteractions(notifications);
        assertTrue(result.completedTaskIds().isEmpty());
        assertTrue(result.movedTaskIds().isEmpty());
    }

    @Test
    void everyMoveAndTheCompletionIsRecordedButDoneTasksAreNot() throws Exception {
        givenSprint(sprint(SPRINT_ID, PROJECT_ID, SprintStatus.ACTIVE, 4));
        givenSprint(sprint(NEXT_SPRINT_ID, PROJECT_ID, SprintStatus.PLANNED, 1));
        when(taskDao.findBySprint(any(), eq(SPRINT_ID))).thenReturn(List.of(
                task(1L, SPRINT_ID, TaskStatus.DONE),
                task(2L, SPRINT_ID, TaskStatus.IN_PROGRESS),
                task(3L, SPRINT_ID, TaskStatus.BLOCKED)));

        SprintCompletionResult result =
                service.completeSprint(lead, SPRINT_ID, new CompleteSprintRequest(NEXT_SPRINT_ID, 4));

        assertEquals(List.of(1L), result.completedTaskIds());
        assertEquals(List.of(2L, 3L), result.movedTaskIds());
        assertEquals(Long.valueOf(NEXT_SPRINT_ID), result.targetSprintId());
        verify(taskDao, never()).moveToSprint(any(), eq(1L), any());
        verify(activity).record(any(), eq(2L), isNull(), eq(LEAD_ID), eq(ActivityType.TASK_MOVED_TO_NEXT_SPRINT),
                eq("Sprint 10"), eq("Sprint 20"));
        verify(activity).record(any(), eq(3L), isNull(), eq(LEAD_ID), eq(ActivityType.TASK_MOVED_TO_NEXT_SPRINT),
                eq("Sprint 10"), eq("Sprint 20"));
        verify(activity).record(any(), isNull(), eq(SPRINT_ID), eq(LEAD_ID), eq(ActivityType.SPRINT_COMPLETED),
                eq("ACTIVE"), eq("COMPLETED"));
    }

    @Test
    void assigneesAreNotifiedOnceEachAfterTheCommitExceptTheLead() throws Exception {
        givenSprint(sprint(SPRINT_ID, PROJECT_ID, SprintStatus.ACTIVE, 4));
        givenSprint(sprint(NEXT_SPRINT_ID, PROJECT_ID, SprintStatus.PLANNED, 1));
        when(taskDao.findBySprint(any(), eq(SPRINT_ID))).thenReturn(List.of(
                task(1L, SPRINT_ID, TaskStatus.IN_PROGRESS, 3L, 4L),
                task(2L, SPRINT_ID, TaskStatus.BLOCKED, 3L, LEAD_ID)));

        service.completeSprint(lead, SPRINT_ID, new CompleteSprintRequest(NEXT_SPRINT_ID, 4));

        InOrder order = inOrder(conn, notifications);
        order.verify(conn).commit();
        ArgumentCaptor<NotificationRequest> sent = ArgumentCaptor.forClass(NotificationRequest.class);
        order.verify(notifications, times(2)).notify(any(), sent.capture());
        List<NotificationRequest> requests = sent.getAllValues();
        assertEquals(List.of(3L), requests.get(0).recipientUserIds());
        assertEquals("Sprint 10 completed: 2 of your tasks moved to Sprint 20.", requests.get(0).message());
        assertEquals(List.of(4L), requests.get(1).recipientUserIds());
        assertEquals("Sprint 10 completed: 1 of your tasks moved to Sprint 20.", requests.get(1).message());
        assertEquals(NotificationType.TASK_MOVED, requests.get(0).type());
        assertEquals(Long.valueOf(PROJECT_ID), requests.get(0).projectId());
        assertTrue(requests.get(0).alsoEmail());
    }

    @Test
    void aNotificationFailureDoesNotUndoACompletedSprint() throws Exception {
        givenSprint(sprint(SPRINT_ID, PROJECT_ID, SprintStatus.ACTIVE, 4));
        when(taskDao.findBySprint(any(), eq(SPRINT_ID))).thenReturn(List.of(
                task(1L, SPRINT_ID, TaskStatus.IN_PROGRESS, 3L)));
        doThrow(new IllegalStateException("mail queue down")).when(notifications).notify(any(), any());

        SprintCompletionResult result = service.completeSprint(lead, SPRINT_ID, new CompleteSprintRequest(null, 4));

        assertEquals(List.of(1L), result.movedTaskIds());
        verify(sprintDao).updateStatus(any(), eq(SPRINT_ID), eq(SprintStatus.COMPLETED), eq(5));
    }

    // ---- helpers -----------------------------------------------------------

    private void givenSprint(Sprint sprint) throws SQLException {
        when(sprintDao.findForUpdate(any(), eq(sprint.sprintId()))).thenReturn(Optional.of(sprint));
        when(sprintDao.findById(any(), eq(sprint.sprintId()))).thenReturn(Optional.of(sprint));
    }

    /** A rejected CompleteSprint must not move a task, change the sprint, log activity or notify anyone. */
    private void verifyNothingChanged() throws SQLException {
        verify(taskDao, never()).moveToSprint(any(), anyLong(), any());
        verify(sprintDao, never()).updateStatus(any(), anyLong(), any(), anyInt());
        verifyNoInteractions(activity, notifications);
    }
}
