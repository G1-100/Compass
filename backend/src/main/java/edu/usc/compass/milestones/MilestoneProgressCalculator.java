package edu.usc.compass.milestones;

import edu.usc.compass.common.Rules;
import edu.usc.compass.milestones.model.MilestoneModels.DeadlineStatus;
import edu.usc.compass.milestones.model.MilestoneModels.LinkedTask;
import edu.usc.compass.milestones.model.MilestoneModels.MilestoneProgress;
import edu.usc.compass.tasks.model.TaskModels.TaskStatus;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;

/**
 * Pure calculation, no database — easy to unit test (Detailed Design 3.3.1 CalculateMilestoneProgress).
 * Owner: Siya. Tests: White box 18, Black box 11 & 12, Stress 15.
 */
public class MilestoneProgressCalculator {

    /**
     * progress = sum(points of Done tasks) / sum(points of all linked tasks) * 100, using EffortLevel.points().
     * No linked tasks -> progress null (UNKNOWN) but still compute deadline status.
     * Deadline status: all Done -> COMPLETE; targetDate before today -> OVERDUE;
     * targetDate within Rules.LATE_RISK_WINDOW_DAYS -> APPROACHING; else ON_SCHEDULE.
     * Example: Done MINOR (1) + unfinished EXTREME (8) -> 11.11%.
     */
    public MilestoneProgress calculate(LocalDate targetDate, List<LinkedTask> linkedTasks, LocalDate today) {
        if (linkedTasks.isEmpty()) {
            return new MilestoneProgress(null, deadlineStatus(targetDate, today, false));
        }
        int totalPoints = 0;
        int donePoints = 0;
        for (LinkedTask task : linkedTasks) {
            int points = task.effort().points();
            totalPoints += points;
            if (task.status() == TaskStatus.DONE) {
                donePoints += points;
            }
        }
        double percent = BigDecimal.valueOf(donePoints)
                .multiply(BigDecimal.valueOf(100))
                .divide(BigDecimal.valueOf(totalPoints), 2, RoundingMode.HALF_UP)
                .doubleValue();
        return new MilestoneProgress(percent, deadlineStatus(targetDate, today, donePoints == totalPoints));
    }

    private DeadlineStatus deadlineStatus(LocalDate targetDate, LocalDate today, boolean complete) {
        if (complete) {
            return DeadlineStatus.COMPLETE;
        }
        if (targetDate.isBefore(today)) {
            return DeadlineStatus.OVERDUE;
        }
        if (!targetDate.isAfter(today.plusDays(Rules.LATE_RISK_WINDOW_DAYS))) {
            return DeadlineStatus.APPROACHING;
        }
        return DeadlineStatus.ON_SCHEDULE;
    }
}
