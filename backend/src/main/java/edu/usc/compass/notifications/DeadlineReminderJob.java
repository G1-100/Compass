package edu.usc.compass.notifications;

import edu.usc.compass.common.db.Database;
import edu.usc.compass.common.jobs.Job;
import edu.usc.compass.notifications.dao.DeadlineReminderDao;
import edu.usc.compass.notifications.dao.DeadlineReminderDao.Claim;
import edu.usc.compass.notifications.model.NotificationModels.NotificationRequest;
import edu.usc.compass.notifications.model.NotificationModels.NotificationType;

import java.sql.Connection;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

/**
 * Deadline reminders (HLR: notifications for upcoming deadlines; leads notified when a project falls behind).
 * <ul>
 *   <li>Task due within {@value #TASK_DUE_DAYS} day: each assignee, once per task and due date.</li>
 *   <li>Project target date within {@value #PROJECT_DUE_DAYS} days: every team member, once per target date.</li>
 *   <li>Project behind schedule (target within {@value #PROJECT_DUE_DAYS} days or passed, and under
 *       {@value #BEHIND_PERCENT}% of effort done): team leads, once per target date.</li>
 * </ul>
 * Claims and notifications commit together; moving a due date re-arms the reminder.
 */
public class DeadlineReminderJob implements Job {

    static final int TASK_DUE_DAYS = 1;
    static final int PROJECT_DUE_DAYS = 7;
    static final double BEHIND_PERCENT = 80.0;

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("EEE, MMM d", Locale.US);

    private final Database db;
    private final DeadlineReminderDao dao;
    private final NotificationService notifications;
    private final Clock clock;

    public DeadlineReminderJob(Database db, DeadlineReminderDao dao, NotificationService notifications, Clock clock) {
        this.db = db;
        this.dao = dao;
        this.notifications = notifications;
        this.clock = clock;
    }

    @Override
    public String name() {
        return "deadline-reminders";
    }

    @Override
    public Duration interval() {
        return Duration.ofMinutes(30);
    }

    @Override
    public void run() {
        LocalDate today = LocalDate.now(clock);
        db.inTransaction(c -> {
            for (Claim t : dao.claimTasksDueSoon(c, today, today.plusDays(TASK_DUE_DAYS))) {
                send(c, t, NotificationType.TASK_DUE_SOON, t.targetId(),
                        "Task \"" + t.name() + "\" is due " + when(t.dueDate(), today) + ".");
            }
            for (Claim p : dao.claimProjectDeadlines(c, today, today.plusDays(PROJECT_DUE_DAYS))) {
                send(c, p, NotificationType.PROJECT_DEADLINE, null,
                        "Project \"" + p.name() + "\" is due " + when(p.dueDate(), today) + ".");
            }
            for (Claim p : dao.claimProjectsBehindSchedule(c, today.plusDays(PROJECT_DUE_DAYS), BEHIND_PERCENT)) {
                String due = p.dueDate().isBefore(today) ? "was due " + DATE.format(p.dueDate())
                        : "is due " + when(p.dueDate(), today);
                send(c, p, NotificationType.PROJECT_BEHIND_SCHEDULE, null,
                        "Project \"" + p.name() + "\" is behind schedule: it " + due
                                + " and less than " + (int) BEHIND_PERCENT + "% of its work is done.");
            }
            return null;
        });
    }

    private void send(Connection c, Claim claim, NotificationType type, Long taskId, String message) {
        notifications.notify(c, new NotificationRequest(List.copyOf(claim.userIds()), type, claim.projectId(),
                taskId, message, true));
    }

    static String when(LocalDate due, LocalDate today) {
        if (due.equals(today)) return "today";
        if (due.equals(today.plusDays(1))) return "tomorrow";
        return "on " + DATE.format(due);
    }
}
