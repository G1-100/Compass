package edu.usc.compass.sprints;

import edu.usc.compass.auth.model.AuthContext;
import edu.usc.compass.milestones.MilestoneDtos.UpdateMilestoneRequest;
import edu.usc.compass.milestones.MilestoneProgressCalculator;
import edu.usc.compass.milestones.MilestoneService;
import edu.usc.compass.milestones.dao.MilestoneDao;
import edu.usc.compass.milestones.model.MilestoneModels.DeadlineStatus;
import edu.usc.compass.milestones.model.MilestoneModels.LinkedTask;
import edu.usc.compass.milestones.model.MilestoneModels.Milestone;
import edu.usc.compass.milestones.model.MilestoneModels.MilestoneView;
import edu.usc.compass.notifications.NotificationService;
import edu.usc.compass.projects.ProjectService;
import edu.usc.compass.sprints.SprintDtos.CompleteSprintRequest;
import edu.usc.compass.sprints.dao.SprintDao;
import edu.usc.compass.sprints.model.SprintModels.Sprint;
import edu.usc.compass.sprints.model.SprintModels.SprintCompletionResult;
import edu.usc.compass.sprints.model.SprintModels.SprintStatus;
import edu.usc.compass.tasks.ActivityService;
import edu.usc.compass.tasks.dao.TaskDao;
import edu.usc.compass.tasks.model.EffortLevel;
import edu.usc.compass.tasks.model.TaskModels.ActivityType;
import edu.usc.compass.tasks.model.TaskModels.TaskStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static edu.usc.compass.sprints.TestSupport.LEAD_ID;
import static edu.usc.compass.sprints.TestSupport.PROJECT_ID;
import static edu.usc.compass.sprints.TestSupport.sprint;
import static edu.usc.compass.sprints.TestSupport.task;
import static edu.usc.compass.sprints.TestSupport.transactionalDatabase;
import static edu.usc.compass.sprints.TestSupport.user;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Testing Plan cases for sprints and milestones. Owner: Siya. */
class SprintsMilestonesTestPlan {

    private static final long SPRINT_ID = 10L;
    private static final long NEXT_SPRINT_ID = 20L;
    private static final long MILESTONE_ID = 7L;
    private static final LocalDate TODAY = LocalDate.of(2026, 11, 22);

    private final AuthContext lead = user(LEAD_ID);

    private Connection conn;
    private SprintDao sprintDao;
    private TaskDao taskDao;
    private ActivityService activity;
    private NotificationService notifications;
    private MilestoneDao milestoneDao;
    private SprintService sprints;
    private MilestoneService milestones;

    @BeforeEach
    void setUp() throws Exception {
        conn = mock(Connection.class);
        sprintDao = mock(SprintDao.class);
        taskDao = mock(TaskDao.class);
        activity = mock(ActivityService.class);
        notifications = mock(NotificationService.class);
        milestoneDao = mock(MilestoneDao.class);
        ProjectService projects = mock(ProjectService.class);
        Clock clock = Clock.fixed(TODAY.atStartOfDay().toInstant(ZoneOffset.UTC), ZoneOffset.UTC);
        sprints = new SprintService(transactionalDatabase(conn), sprintDao, taskDao, projects, activity, notifications);
        milestones = new MilestoneService(transactionalDatabase(conn), milestoneDao, new MilestoneProgressCalculator(),
                projects, clock);
    }

    private void givenSprint(Sprint sprint) throws SQLException {
        when(sprintDao.findForUpdate(any(), eq(sprint.sprintId()))).thenReturn(Optional.of(sprint));
        when(sprintDao.findById(any(), eq(sprint.sprintId()))).thenReturn(Optional.of(sprint));
    }

    private void givenActiveSprintWithPlannedTarget() throws SQLException {
        givenSprint(sprint(SPRINT_ID, PROJECT_ID, SprintStatus.ACTIVE, 4));
        givenSprint(sprint(NEXT_SPRINT_ID, PROJECT_ID, SprintStatus.PLANNED, 1));
    }

    // ---- white box ---------------------------------------------------------

    /** WB 8: the final activity write fails after every task was moved, so the whole completion is undone. */
    @Test
    void wb8_completeSprintRollsBackWhenRecordActivityThrows() throws Exception {
        givenActiveSprintWithPlannedTarget();
        when(taskDao.findBySprint(any(), eq(SPRINT_ID))).thenReturn(List.of(
                task(1L, SPRINT_ID, TaskStatus.IN_PROGRESS, 3L), task(2L, SPRINT_ID, TaskStatus.BLOCKED, 4L)));
        doThrow(new IllegalStateException("activity log down")).when(activity)
                .record(any(), isNull(), eq(SPRINT_ID), anyLong(), eq(ActivityType.SPRINT_COMPLETED), any(), any());

        assertThrows(IllegalStateException.class,
                () -> sprints.completeSprint(lead, SPRINT_ID, new CompleteSprintRequest(NEXT_SPRINT_ID, 4)));

        verify(taskDao, times(2)).moveToSprint(any(), anyLong(), eq(NEXT_SPRINT_ID));
        verify(conn).rollback();
        verify(conn, never()).commit();
        verifyNoInteractions(notifications);
    }

    /** WB 17: the second task fails to move, so the first move is rolled back and nothing is announced. */
    @Test
    void wb17_completeSprintFailsHalfwayMovesNothing() throws Exception {
        givenActiveSprintWithPlannedTarget();
        when(taskDao.findBySprint(any(), eq(SPRINT_ID))).thenReturn(List.of(
                task(1L, SPRINT_ID, TaskStatus.IN_PROGRESS, 3L), task(2L, SPRINT_ID, TaskStatus.BLOCKED, 4L)));
        doThrow(new IllegalStateException("db error")).when(taskDao).moveToSprint(any(), eq(2L), any());

        assertThrows(IllegalStateException.class,
                () -> sprints.completeSprint(lead, SPRINT_ID, new CompleteSprintRequest(NEXT_SPRINT_ID, 4)));

        verify(conn).rollback();
        verify(conn, never()).commit();
        verify(sprintDao, never()).updateStatus(any(), anyLong(), any(), anyInt());
        verify(activity, never()).record(any(), any(), any(), anyLong(), eq(ActivityType.SPRINT_COMPLETED), any(), any());
        verifyNoInteractions(notifications);
    }

    /** WB 18: progress is effort weighted, so one done MINOR next to one open EXTREME is 11.11 percent. */
    @Test
    void wb18_milestoneProgressCalculation() {
        MilestoneProgressCalculator calculator = new MilestoneProgressCalculator();
        LocalDate target = TODAY.plusDays(30);

        assertEquals(11.11, calculator.calculate(target, List.of(
                new LinkedTask(EffortLevel.MINOR, TaskStatus.DONE),
                new LinkedTask(EffortLevel.EXTREME, TaskStatus.IN_PROGRESS)), TODAY).progressPercent());
        assertEquals(100.0, calculator.calculate(target, List.of(
                new LinkedTask(EffortLevel.HIGH, TaskStatus.DONE)), TODAY).progressPercent());
        assertEquals(DeadlineStatus.COMPLETE, calculator.calculate(target, List.of(
                new LinkedTask(EffortLevel.HIGH, TaskStatus.DONE)), TODAY).deadlineStatus());
        assertEquals(DeadlineStatus.OVERDUE, calculator.calculate(TODAY.minusDays(1), List.of(
                new LinkedTask(EffortLevel.HIGH, TaskStatus.BLOCKED)), TODAY).deadlineStatus());
    }

    // ---- black box ---------------------------------------------------------

    /** BB 9: done tasks stay, unfinished ones go to the chosen sprint or back to the backlog. */
    @Test
    void bb9_unfinishedTasksMoveToTargetOrBacklog() throws Exception {
        givenActiveSprintWithPlannedTarget();
        when(taskDao.findBySprint(any(), eq(SPRINT_ID))).thenReturn(List.of(
                task(1L, SPRINT_ID, TaskStatus.DONE),
                task(2L, SPRINT_ID, TaskStatus.IN_PROGRESS),
                task(3L, SPRINT_ID, TaskStatus.NOT_STARTED)));

        SprintCompletionResult toTarget =
                sprints.completeSprint(lead, SPRINT_ID, new CompleteSprintRequest(NEXT_SPRINT_ID, 4));
        SprintCompletionResult toBacklog =
                sprints.completeSprint(lead, SPRINT_ID, new CompleteSprintRequest(null, 4));

        assertEquals(List.of(1L), toTarget.completedTaskIds());
        assertEquals(List.of(2L, 3L), toTarget.movedTaskIds());
        assertEquals(Long.valueOf(NEXT_SPRINT_ID), toTarget.targetSprintId());
        assertEquals(List.of(2L, 3L), toBacklog.movedTaskIds());
        assertNull(toBacklog.targetSprintId());
        verify(taskDao).moveToSprint(any(), eq(2L), eq(NEXT_SPRINT_ID));
        verify(taskDao).moveToSprint(any(), eq(3L), eq(NEXT_SPRINT_ID));
        verify(taskDao).moveToSprint(any(), eq(2L), isNull());
        verify(taskDao).moveToSprint(any(), eq(3L), isNull());
        verify(taskDao, never()).moveToSprint(any(), eq(1L), any());
        verify(activity, times(2)).record(any(), anyLong(), isNull(), eq(LEAD_ID),
                eq(ActivityType.TASK_MOVED_TO_NEXT_SPRINT), eq("Sprint 10"), eq("Sprint 20"));
        verify(activity, times(2)).record(any(), anyLong(), isNull(), eq(LEAD_ID),
                eq(ActivityType.TASK_RETURNED_TO_BACKLOG), eq("Sprint 10"), eq("Backlog"));
    }

    // ---- regression --------------------------------------------------------

    /** Reg 3: moving a milestone date changes only the milestone, never its tasks or their links. */
    @Test
    void reg3_editingMilestoneDateKeepsTaskDeadlines() throws Exception {
        Milestone before = new Milestone(MILESTONE_ID, PROJECT_ID, "Beta", null, TODAY.plusDays(30), Instant.EPOCH, 2);
        LocalDate newDate = TODAY.plusDays(45);
        when(milestoneDao.findById(any(), eq(MILESTONE_ID))).thenReturn(Optional.of(before));
        when(milestoneDao.findLinkedTasks(any(), eq(MILESTONE_ID))).thenReturn(List.of(
                new LinkedTask(EffortLevel.MODERATE, TaskStatus.IN_PROGRESS)));
        when(milestoneDao.findLinkedTaskIds(any(), eq(MILESTONE_ID))).thenReturn(List.of(10L, 11L));
        when(milestoneDao.update(any(), eq(MILESTONE_ID), any(), any(), any(), eq(2))).thenReturn(true);

        MilestoneView view = milestones.update(lead, MILESTONE_ID, new UpdateMilestoneRequest(null, null, newDate, 2));

        assertEquals(List.of(10L, 11L), view.linkedTaskIds());
        verify(milestoneDao).update(any(), eq(MILESTONE_ID), eq("Beta"), isNull(), eq(newDate), eq(2));
        verify(milestoneDao, never()).linkTasks(any(), anyLong(), any());
        verify(milestoneDao, never()).replaceLinkedTasks(any(), anyLong(), any());
        verify(milestoneDao, never()).delete(any(), anyLong());
        verifyNoInteractions(taskDao);
    }

    /** Reg 4: completing one sprint moves only that sprint's unfinished tasks, one move per task. */
    @Test
    void reg4_movingOneBacklogTaskMovesOnlyThatTask() throws Exception {
        givenActiveSprintWithPlannedTarget();
        when(taskDao.findBySprint(any(), eq(SPRINT_ID))).thenReturn(List.of(
                task(1L, SPRINT_ID, TaskStatus.DONE), task(2L, SPRINT_ID, TaskStatus.BLOCKED)));

        SprintCompletionResult result =
                sprints.completeSprint(lead, SPRINT_ID, new CompleteSprintRequest(NEXT_SPRINT_ID, 4));

        assertEquals(List.of(2L), result.movedTaskIds());
        verify(taskDao, times(1)).moveToSprint(any(), anyLong(), any());
        verify(taskDao).moveToSprint(any(), eq(2L), eq(NEXT_SPRINT_ID));
        verify(taskDao, never()).findBySprint(any(), eq(NEXT_SPRINT_ID));
    }
}
