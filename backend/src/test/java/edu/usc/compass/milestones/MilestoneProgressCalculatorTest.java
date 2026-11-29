package edu.usc.compass.milestones;

import edu.usc.compass.milestones.model.MilestoneModels.DeadlineStatus;
import edu.usc.compass.milestones.model.MilestoneModels.LinkedTask;
import edu.usc.compass.milestones.model.MilestoneModels.MilestoneProgress;
import edu.usc.compass.tasks.model.EffortLevel;
import edu.usc.compass.tasks.model.TaskModels.TaskStatus;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Pure unit tests for the effort-weighted progress and deadline status. Owner: Siya. */
class MilestoneProgressCalculatorTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 11, 22);
    private static final LocalDate FAR = TODAY.plusDays(30);

    private final MilestoneProgressCalculator calculator = new MilestoneProgressCalculator();

    private static LinkedTask done(EffortLevel effort) {
        return new LinkedTask(effort, TaskStatus.DONE);
    }

    private static LinkedTask open(EffortLevel effort) {
        return new LinkedTask(effort, TaskStatus.IN_PROGRESS);
    }

    private MilestoneProgress calc(LocalDate target, LinkedTask... tasks) {
        return calculator.calculate(target, List.of(tasks), TODAY);
    }

    // ---- progress ----------------------------------------------------------

    @Test
    void doneMinorAndOpenExtremeGivesElevenPointOneOnePercent() {
        assertEquals(11.11, calc(FAR, done(EffortLevel.MINOR), open(EffortLevel.EXTREME)).progressPercent());
    }

    @Test
    void progressIsWeightedByEffortNotByTaskCount() {
        // 2 of 3 tasks done, but the open one is worth 8 of 12 points
        assertEquals(33.33, calc(FAR, done(EffortLevel.MINOR), done(EffortLevel.MODERATE), open(EffortLevel.EXTREME))
                .progressPercent(), 0.0001);
    }

    @Test
    void everyEffortLevelUsesItsPoints() {
        assertEquals(50.0, calc(FAR, done(EffortLevel.MINOR), open(EffortLevel.MINOR)).progressPercent());
        assertEquals(75.0, calc(FAR, done(EffortLevel.MODERATE), done(EffortLevel.MODERATE), open(EffortLevel.MODERATE),
                done(EffortLevel.MODERATE)).progressPercent());
        assertEquals(62.5, calc(FAR, done(EffortLevel.HIGH), open(EffortLevel.MODERATE)).progressPercent());
        assertEquals(8.0 * 100 / 9, calc(FAR, done(EffortLevel.EXTREME), open(EffortLevel.MINOR)).progressPercent(), 0.01);
    }

    @Test
    void noDoneTasksIsZeroAndAllDoneIsOneHundred() {
        assertEquals(0.0, calc(FAR, open(EffortLevel.HIGH), open(EffortLevel.MINOR)).progressPercent());
        assertEquals(100.0, calc(FAR, done(EffortLevel.HIGH), done(EffortLevel.MINOR)).progressPercent());
    }

    @Test
    void onlyDoneCountsAsProgress() {
        for (TaskStatus status : List.of(TaskStatus.NOT_STARTED, TaskStatus.IN_PROGRESS, TaskStatus.BLOCKED)) {
            LinkedTask task = new LinkedTask(EffortLevel.HIGH, status);
            assertEquals(0.0, calc(FAR, task).progressPercent(), "status " + status);
        }
    }

    @Test
    void noLinkedTasksMeansProgressUnavailableButTheDeadlineStillApplies() {
        MilestoneProgress overdue = calc(TODAY.minusDays(1));
        MilestoneProgress later = calc(FAR);

        assertNull(overdue.progressPercent());
        assertEquals(DeadlineStatus.OVERDUE, overdue.deadlineStatus());
        assertNull(later.progressPercent());
        assertEquals(DeadlineStatus.ON_SCHEDULE, later.deadlineStatus());
    }

    @Test
    void aLargeMilestoneStaysAccurate() {
        List<LinkedTask> tasks = IntStream.range(0, 500)
                .mapToObj(i -> i < 125 ? done(EffortLevel.MODERATE) : open(EffortLevel.MODERATE))
                .toList();

        assertEquals(25.0, calculator.calculate(FAR, tasks, TODAY).progressPercent());
    }

    // ---- deadline status ---------------------------------------------------

    @Test
    void allTasksDoneIsCompleteEvenAfterThePassedDeadline() {
        assertEquals(DeadlineStatus.COMPLETE, calc(TODAY.minusDays(10), done(EffortLevel.HIGH)).deadlineStatus());
        assertEquals(DeadlineStatus.COMPLETE, calc(FAR, done(EffortLevel.HIGH)).deadlineStatus());
    }

    @Test
    void aPastTargetDateWithUnfinishedWorkIsOverdue() {
        assertEquals(DeadlineStatus.OVERDUE, calc(TODAY.minusDays(1), done(EffortLevel.MINOR), open(EffortLevel.MINOR))
                .deadlineStatus());
    }

    @Test
    void aTargetDateOfTodayIsApproachingNotOverdue() {
        assertEquals(DeadlineStatus.APPROACHING, calc(TODAY, open(EffortLevel.MINOR)).deadlineStatus());
    }

    @Test
    void theApproachingWindowIsSevenDaysInclusive() {
        assertEquals(DeadlineStatus.APPROACHING, calc(TODAY.plusDays(7), open(EffortLevel.MINOR)).deadlineStatus());
        assertEquals(DeadlineStatus.ON_SCHEDULE, calc(TODAY.plusDays(8), open(EffortLevel.MINOR)).deadlineStatus());
    }
}
