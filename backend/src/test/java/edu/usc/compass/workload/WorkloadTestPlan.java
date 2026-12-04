package edu.usc.compass.workload;

import edu.usc.compass.checkins.dao.CheckinDao;
import edu.usc.compass.common.Severity;
import edu.usc.compass.common.db.Database;
import edu.usc.compass.notifications.NotificationService;
import edu.usc.compass.projects.ProjectService;
import edu.usc.compass.projects.dao.ProjectDao;
import edu.usc.compass.tasks.dao.CommentDao;
import edu.usc.compass.tasks.dao.TaskDao;
import edu.usc.compass.tasks.model.EffortLevel;
import edu.usc.compass.tasks.model.TaskModels.AssignmentRow;
import edu.usc.compass.tasks.model.TaskModels.SuggestionStatus;
import edu.usc.compass.tasks.model.TaskModels.Task;
import edu.usc.compass.tasks.model.TaskModels.TaskStatus;
import edu.usc.compass.teams.dao.MembershipDao;
import edu.usc.compass.teams.model.TeamModels.Membership;
import edu.usc.compass.teams.model.TeamRole;
import edu.usc.compass.workload.dao.AlertDao;
import edu.usc.compass.workload.model.WorkloadModels.AlertType;
import edu.usc.compass.workload.model.WorkloadModels.Availability;
import edu.usc.compass.workload.model.WorkloadModels.MemberWorkload;
import edu.usc.compass.workload.model.WorkloadModels.WorkloadFlag;
import edu.usc.compass.workload.model.WorkloadModels.WorkloadResult;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.Connection;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Testing Plan cases for workload and risk detection. Owner: Liv. */
class WorkloadTestPlan {

    private static final long PROJECT = 1L;
    private static final long TEAM = 10L;
    private static final long ALICE = 100L;
    private static final long BOB = 200L;
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 4);
    private static final Map<Long, String> NAMES = Map.of(ALICE, "Alice", BOB, "Bob");

    private final WorkloadCalculator calculator = new WorkloadCalculator();

    // ---------------------------------------------------------------- WorkloadCalculator

    @Test
    void wb9_edgeCases_zeroTotals_exactly20Points_equalSplit() {
        // Zero totals: no assignments and no hours never divide by zero.
        WorkloadResult empty = calculator.calculate(List.of(), List.of(), NAMES);
        assertTrue(empty.insufficientData());
        assertTrue(empty.members().isEmpty());

        // Exactly 20 points apart is BALANCED: the threshold is strictly greater than.
        // Alice: 5 of 10 points (0.5) vs 3 of 10 hours (0.3). Bob: 0.5 vs 0.7.
        WorkloadResult edge = calculator.calculate(
                List.of(row(1, ALICE, EffortLevel.HIGH, null, 1), row(2, BOB, EffortLevel.HIGH, null, 1)),
                List.of(hours(ALICE, 3), hours(BOB, 7)),
                NAMES);
        assertFalse(edge.insufficientData());
        assertEquals(WorkloadFlag.BALANCED, member(edge, ALICE).flag());
        assertEquals(WorkloadFlag.BALANCED, member(edge, BOB).flag());

        // Equal split: one 5-point task with two assignees and no percentages gives 2.5 each.
        WorkloadResult split = calculator.calculate(
                List.of(row(3, ALICE, EffortLevel.HIGH, null, 2), row(3, BOB, EffortLevel.HIGH, null, 2)),
                List.of(hours(ALICE, 10), hours(BOB, 10)),
                NAMES);
        assertEquals(2.5, member(split, ALICE).assignedPoints(), 1e-9);
        assertEquals(2.5, member(split, BOB).assignedPoints(), 1e-9);
        assertEquals(0.5, member(split, ALICE).assignedShare(), 1e-9);
        assertEquals(WorkloadFlag.BALANCED, member(split, BOB).flag());
    }

    @Test
    void wb13_missingDataReturnsInsufficientData() {
        // Work exists but nobody reported availability.
        WorkloadResult noHours = calculator.calculate(
                List.of(row(1, ALICE, EffortLevel.MODERATE, null, 1)), List.of(), NAMES);
        assertTrue(noHours.insufficientData());
        assertTrue(noHours.members().isEmpty());

        // Availability exists but every assigned task is Done, so there are no open points.
        WorkloadResult allDone = calculator.calculate(
                List.of(new AssignmentRow(2, ALICE, EffortLevel.EXTREME, TaskStatus.DONE, null, null, 1)),
                List.of(hours(ALICE, 10)), NAMES);
        assertTrue(allDone.insufficientData());

        // Everyone reported zero hours.
        WorkloadResult zeroHours = calculator.calculate(
                List.of(row(3, ALICE, EffortLevel.MINOR, null, 1)), List.of(hours(ALICE, 0)), NAMES);
        assertTrue(zeroHours.insufficientData());
    }

    @Test
    void wb14_splittingWorkBetweenMembers() {
        // An 8-point task split 75/25 plus a 3-point task Alice owns alone: Alice 9, Bob 2 (of 11).
        WorkloadResult result = calculator.calculate(
                List.of(
                        row(1, ALICE, EffortLevel.EXTREME, new BigDecimal("75"), 2),
                        row(1, BOB, EffortLevel.EXTREME, new BigDecimal("25"), 2),
                        row(2, ALICE, EffortLevel.MODERATE, null, 1)),
                List.of(hours(ALICE, 10), hours(BOB, 10)),
                NAMES);

        MemberWorkload alice = member(result, ALICE);
        MemberWorkload bob = member(result, BOB);
        assertEquals(9.0, alice.assignedPoints(), 1e-9);
        assertEquals(2.0, bob.assignedPoints(), 1e-9);
        assertEquals(9.0 / 11, alice.assignedShare(), 1e-9);
        assertEquals(0.5, alice.expectedShare(), 1e-9);
        assertEquals(WorkloadFlag.OVERLOAD, alice.flag());
        assertEquals(WorkloadFlag.AVAILABLE_CAPACITY, bob.flag());
        assertEquals("Alice", alice.displayName());

        // Reporting overload flags the member even when the numbers are balanced.
        WorkloadResult reported = calculator.calculate(
                List.of(row(3, ALICE, EffortLevel.HIGH, null, 1), row(4, BOB, EffortLevel.HIGH, null, 1)),
                List.of(new Availability(PROJECT, ALICE, BigDecimal.TEN, true, Instant.EPOCH), hours(BOB, 10)),
                NAMES);
        assertEquals(WorkloadFlag.OVERLOAD, member(reported, ALICE).flag());
        assertEquals(WorkloadFlag.BALANCED, member(reported, BOB).flag());
    }

    // ---------------------------------------------------------------- DriftDetector + AlertService

    /** Mocks for the drift detector, wired to a real AlertService over a mocked AlertDao. */
    private static final class DriftFixture {
        final TaskDao taskDao = mock(TaskDao.class);
        final CommentDao commentDao = mock(CommentDao.class);
        final CheckinDao checkinDao = mock(CheckinDao.class);
        final MembershipDao membershipDao = mock(MembershipDao.class);
        final ProjectDao projectDao = mock(ProjectDao.class);
        final AlertDao alertDao = mock(AlertDao.class);
        final NotificationService notifications = mock(NotificationService.class);
        final Connection c = mock(Connection.class);
        final AlertService alerts = new AlertService(mock(Database.class), alertDao, mock(ProjectService.class),
                notifications, projectDao, membershipDao);
        final DriftDetector detector =
                new DriftDetector(taskDao, commentDao, checkinDao, membershipDao, alerts, projectDao);

        DriftFixture(Membership... members) throws Exception {
            when(projectDao.findTeamId(any(), eq(PROJECT))).thenReturn(TEAM);
            when(membershipDao.findByTeam(any(), eq(TEAM))).thenReturn(List.of(members));
            when(taskDao.findLastStatusChangeBy(any(), anyLong(), anyLong())).thenReturn(Optional.empty());
            when(commentDao.findLastCommentBy(any(), anyLong(), anyLong())).thenReturn(Optional.empty());
            when(checkinDao.findLastUpdateTime(any(), anyLong(), anyLong())).thenReturn(Optional.empty());
            when(taskDao.findIncompleteAssigned(any(), anyLong(), anyLong(), any())).thenReturn(List.of());
        }

        void dueTask(long userId, LocalDate due) {
            when(taskDao.findIncompleteAssigned(any(), eq(PROJECT), eq(userId), any()))
                    .thenReturn(List.of(task(500 + userId, due)));
        }
    }

    @Test
    void wb15_driftUsesJoinDateWhenNoActivity() throws Exception {
        // Alice joined 10 days ago and Bob 3 days ago; neither has any activity. Both have a task due in 5 days.
        Membership alice = membership(ALICE, "Alice", TeamRole.MEMBER, TODAY.minusDays(10));
        Membership bob = membership(BOB, "Bob", TeamRole.LEAD, TODAY.minusDays(3));
        DriftFixture f = new DriftFixture(alice, bob);
        f.dueTask(ALICE, TODAY.plusDays(5));
        f.dueTask(BOB, TODAY.plusDays(5));
        when(f.alertDao.insertIfNoneOpen(any(), anyLong(), any(), any(), any(), any(), any(), any()))
                .thenReturn(Optional.of(1L));

        f.detector.detectWorkloadDrift(f.c, PROJECT, TODAY);

        // Alice's join date is 10 days back, past the 7-day limit: one MEDIUM drift alert (nothing is overdue).
        verify(f.alertDao).insertIfNoneOpen(any(), eq(PROJECT), eq(ALICE), isNull(), eq(AlertType.WORKLOAD_DRIFT),
                eq(Severity.MEDIUM), contains("no activity for 10 days"), any());
        // Bob joined 3 days ago, so he is not drifting: his alert (if any) is resolved instead.
        verify(f.alertDao, never()).insertIfNoneOpen(any(), anyLong(), eq(BOB), any(), any(), any(), any(), any());
        verify(f.alertDao).resolveOpen(any(), eq(PROJECT), eq(BOB), isNull(), eq(AlertType.WORKLOAD_DRIFT));
        // Alice and the lead (Bob) are notified.
        verify(f.notifications).notify(any(), argThat(req ->
                req.recipientUserIds().containsAll(List.of(ALICE, BOB))));
    }

    @Test
    void wb16_noDuplicateDriftAlerts_resolvesAfterActivity() throws Exception {
        Membership alice = membership(ALICE, "Alice", TeamRole.MEMBER, TODAY.minusDays(30));
        DriftFixture f = new DriftFixture(alice);
        f.dueTask(ALICE, TODAY.minusDays(1)); // overdue
        // The first sweep creates the alert; the DAO reports one already open on the second sweep.
        when(f.alertDao.insertIfNoneOpen(any(), anyLong(), any(), any(), any(), any(), any(), any()))
                .thenReturn(Optional.of(1L), Optional.empty());

        f.detector.detectWorkloadDrift(f.c, PROJECT, TODAY);
        f.detector.detectWorkloadDrift(f.c, PROJECT, TODAY);

        // Overdue work makes it HIGH. The second sweep found an open alert, so only one notification went out.
        verify(f.alertDao, times(2)).insertIfNoneOpen(any(), eq(PROJECT), eq(ALICE), isNull(),
                eq(AlertType.WORKLOAD_DRIFT), eq(Severity.HIGH), anyString(), any());
        verify(f.notifications, times(1)).notify(any(), any());
        verify(f.alertDao, never()).resolveOpen(any(), anyLong(), any(), any(), any());

        // Alice comments yesterday: the next sweep resolves her drift alert and raises nothing new.
        when(f.commentDao.findLastCommentBy(any(), eq(PROJECT), eq(ALICE)))
                .thenReturn(Optional.of(TODAY.minusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC)));
        f.detector.detectWorkloadDrift(f.c, PROJECT, TODAY);

        verify(f.alertDao).resolveOpen(any(), eq(PROJECT), eq(ALICE), isNull(), eq(AlertType.WORKLOAD_DRIFT));
        verify(f.alertDao, times(2)).insertIfNoneOpen(any(), anyLong(), any(), any(), any(), any(), any(), any());
        verify(f.notifications, times(1)).notify(any(), any());
    }

    // ---------------------------------------------------------------- helpers

    private static AssignmentRow row(long taskId, long userId, EffortLevel effort, BigDecimal percent, int assignees) {
        return new AssignmentRow(taskId, userId, effort, TaskStatus.IN_PROGRESS, null, percent, assignees);
    }

    private static Availability hours(long userId, int hoursPerWeek) {
        return new Availability(PROJECT, userId, BigDecimal.valueOf(hoursPerWeek), false, Instant.EPOCH);
    }

    private static MemberWorkload member(WorkloadResult result, long userId) {
        return result.members().stream().filter(m -> m.userId() == userId).findFirst().orElseThrow();
    }

    private static Membership membership(long userId, String name, TeamRole role, LocalDate joined) {
        return new Membership(userId * 10, TEAM, userId, name, role,
                joined.atStartOfDay().toInstant(ZoneOffset.UTC), 1);
    }

    private static Task task(long taskId, LocalDate due) {
        return new Task(taskId, PROJECT, null, "Task " + taskId, null, due, EffortLevel.MODERATE,
                TaskStatus.IN_PROGRESS, SuggestionStatus.APPROVED, null, ALICE, Instant.EPOCH, Instant.EPOCH, 1,
                List.of(), due.isBefore(TODAY), null);
    }
}
