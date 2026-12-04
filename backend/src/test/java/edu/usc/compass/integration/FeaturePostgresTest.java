package edu.usc.compass.integration;

import edu.usc.compass.auth.model.AuthContext;
import edu.usc.compass.common.ErrorCode;
import edu.usc.compass.common.PageRequest;
import edu.usc.compass.notifications.DeadlineReminderJob;
import edu.usc.compass.notifications.dao.DeadlineReminderDao;
import edu.usc.compass.projects.model.ProjectModels.ActivityItem;
import edu.usc.compass.projects.model.ProjectModels.ActivityWeek;
import edu.usc.compass.projects.model.ProjectModels.DashboardView;
import edu.usc.compass.tasks.TaskDtos.CreateTaskRequest;
import edu.usc.compass.tasks.TaskDtos.TaskFilter;
import edu.usc.compass.tasks.TaskDtos.TaskSort;
import edu.usc.compass.tasks.TaskDtos.UpdateStatusRequest;
import edu.usc.compass.tasks.model.EffortLevel;
import edu.usc.compass.tasks.model.TaskModels.ActivityEntry;
import edu.usc.compass.tasks.model.TaskModels.Task;
import edu.usc.compass.tasks.model.TaskModels.TaskStatus;
import edu.usc.compass.teams.model.TeamRole;
import edu.usc.compass.workload.model.WorkloadModels.WorkloadResult;
import org.junit.jupiter.api.Test;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The features added to close gaps against the planning docs (deadline reminders, lead notifications, dashboard
 * check-in/alert/activity panels, members' own workload) and Testing Plan Regression 6, 7 and 13.
 */
class FeaturePostgresTest extends PostgresFixture {

    private DeadlineReminderJob reminders() {
        return new DeadlineReminderJob(db, new DeadlineReminderDao(), notifications, clock);
    }

    private List<String> notificationsOf(String type) {
        return strings("SELECT user_id || ':' || COALESCE(task_id::text, project_id::text) FROM notifications "
                + "WHERE notif_type = '" + type + "' ORDER BY user_id, notif_id");
    }

    // ---- deadline reminders ----------------------------------------------------------------------------------

    @Test
    void taskDueSoonRemindsEachAssigneeOnceEvenWithOverlappingRunsAndAgainWhenTheDateMoves() throws Exception {
        execute("""
                UPDATE tasks SET due_date = CURRENT_DATE + 1 WHERE task_id = 3;            -- Jordan, due tomorrow
                INSERT INTO task_assignees (task_id, user_id) VALUES (3, 3);              -- and Alex
                UPDATE tasks SET due_date = CURRENT_DATE WHERE task_id = 1;               -- Done: never reminded
                INSERT INTO projects (team_id, name, created_by, archived_at) VALUES (1, 'Old', 2, now());
                INSERT INTO tasks (project_id, title, effort, created_by, due_date) VALUES (2, 'Archived', 'MINOR', 2, CURRENT_DATE);
                INSERT INTO task_assignees (task_id, user_id) VALUES (5, 3);
                """);

        List<Callable<Object>> runs = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            runs.add(() -> {
                reminders().run();
                return "ok";
            });
        }
        assertEquals(List.of("ok", "ok", "ok", "ok"), race(runs));
        assertEquals(List.of("3:3", "4:3"), notificationsOf("TASK_DUE_SOON"), "one per assignee, no duplicates");
        assertEquals(2, count("SELECT COUNT(*) FROM email_queue WHERE subject IS NOT NULL"), "reminders are emailed");

        reminders().run();
        assertEquals(2, notificationsOf("TASK_DUE_SOON").size(), "a later run sends nothing new");

        execute("UPDATE tasks SET due_date = CURRENT_DATE WHERE task_id = 3");
        reminders().run();
        assertEquals(List.of("3:3", "3:3", "4:3", "4:3"), notificationsOf("TASK_DUE_SOON"), "a moved due date re-arms it");
        assertTrue(strings("SELECT message FROM notifications WHERE notif_type = 'TASK_DUE_SOON' ORDER BY notif_id DESC LIMIT 1")
                .get(0).contains("is due today"));
    }

    @Test
    void projectDeadlineRemindsTheTeamAndBehindScheduleRemindsOnlyLeads() {
        reminders().run();
        assertEquals(List.of(), notificationsOf("PROJECT_DEADLINE"), "30 days out is not upcoming");

        // 1 of 12 effort points done (8%) with the target five days away.
        execute("UPDATE projects SET target_date = CURRENT_DATE + 5 WHERE project_id = 1");
        reminders().run();
        reminders().run();
        assertEquals(List.of("2:1", "3:1", "4:1"), notificationsOf("PROJECT_DEADLINE"));
        assertEquals(List.of("2:1"), notificationsOf("PROJECT_BEHIND_SCHEDULE"), "leads only, once");

        // A finished project in the same window: due reminder yes, behind-schedule no.
        execute("""
                INSERT INTO projects (team_id, name, created_by, target_date) VALUES (1, 'Nearly done', 2, CURRENT_DATE + 2);
                INSERT INTO tasks (project_id, title, effort, status, created_by) VALUES
                  (2, 'A', 'HIGH', 'DONE', 2), (2, 'B', 'MINOR', 'NOT_STARTED', 2);
                """);
        reminders().run();
        assertEquals(List.of("2:1", "2:2", "3:1", "3:2", "4:1", "4:2"), notificationsOf("PROJECT_DEADLINE"));
        assertEquals(List.of("2:1"), notificationsOf("PROJECT_BEHIND_SCHEDULE"), "5 of 6 points done is on track");

        // Completed projects get neither, even when the date moves.
        execute("UPDATE projects SET status = 'COMPLETED', target_date = CURRENT_DATE + 1 WHERE project_id = 1");
        reminders().run();
        assertEquals(6, notificationsOf("PROJECT_DEADLINE").size());
        assertEquals(1, notificationsOf("PROJECT_BEHIND_SCHEDULE").size());
    }

    @Test
    void overdueUnfinishedProjectIsBehindSchedule() {
        execute("UPDATE projects SET target_date = CURRENT_DATE - 3 WHERE project_id = 1");
        reminders().run();
        assertEquals(List.of(), notificationsOf("PROJECT_DEADLINE"), "past dates are not 'upcoming'");
        assertEquals(List.of("2:1"), notificationsOf("PROJECT_BEHIND_SCHEDULE"));
        assertTrue(strings("SELECT message FROM notifications WHERE notif_type = 'PROJECT_BEHIND_SCHEDULE'").get(0)
                .contains("was due"));
    }

    // ---- lead notifications ----------------------------------------------------------------------------------

    @Test
    void completingATaskNotifiesTheLeads() {
        Task task = tasks.get(JORDAN, 3);
        tasks.updateStatus(JORDAN, 3, new UpdateStatusRequest(TaskStatus.DONE, task.version()));
        assertEquals(List.of("2:3"), notificationsOf("TASK_COMPLETED"));

        Task reopened = tasks.updateStatus(LEAD, 3, new UpdateStatusRequest(TaskStatus.IN_PROGRESS, tasks.get(LEAD, 3).version()));
        tasks.updateStatus(LEAD, 3, new UpdateStatusRequest(TaskStatus.DONE, reopened.version()));
        assertEquals(List.of("2:3"), notificationsOf("TASK_COMPLETED"), "the lead is not told about their own change");
    }

    // ---- dashboard panels ------------------------------------------------------------------------------------

    @Test
    void dashboardShowsCheckinCompletionUnreadCountsAlertsForLeadsAndWeeklyActivity() {
        execute("""
                INSERT INTO checkins (team_id, scheduled_at, status, created_by, completed_at) VALUES
                  (1, now() - INTERVAL '2 days', 'COMPLETED', 2, now() - INTERVAL '2 days'),   -- 1: last
                  (1, now() + INTERVAL '1 day', 'CANCELED', 2, NULL),                          -- 2: skipped
                  (1, now() + INTERVAL '2 days', 'SCHEDULED', 2, NULL),                        -- 3: next
                  (1, now() + INTERVAL '9 days', 'SCHEDULED', 2, NULL);                        -- 4: later
                INSERT INTO checkin_updates (checkin_id, user_id, completed_work) VALUES
                  (1, 3, 'x'), (1, 4, 'y'), (3, 3, 'z');
                INSERT INTO notifications (user_id, notif_type, project_id, message, is_read) VALUES
                  (3, 'CUSTOM', 1, 'a', FALSE), (3, 'CUSTOM', 1, 'b', FALSE), (3, 'CUSTOM', 1, 'c', TRUE),
                  (3, 'CUSTOM', NULL, 'd', FALSE), (2, 'CUSTOM', 1, 'e', FALSE);
                INSERT INTO workload_alerts (project_id, user_id, alert_type, severity, reason, rule_version, status) VALUES
                  (1, 3, 'OVERLOAD', 'MEDIUM', 'r', 'v1', 'OPEN'),
                  (1, 4, 'OVERLOAD', 'MEDIUM', 'r', 'v1', 'RESOLVED');
                INSERT INTO task_activity (task_id, actor_user_id, activity_type, created_at) VALUES
                  (2, 2, 'TASK_CREATED', now() - INTERVAL '21 days'),
                  (2, 2, 'TASK_CREATED', now() - INTERVAL '120 days');                       -- outside 8 weeks
                """);
        tasks.updateStatus(ALEX, 2, new UpdateStatusRequest(TaskStatus.BLOCKED, tasks.get(ALEX, 2).version()));

        DashboardView alex = dashboard.getDashboard(ALEX, 1);
        assertNotNull(alex.nextCheckin());
        assertEquals(3, alex.nextCheckin().checkinId(), "canceled check-ins are skipped");
        assertEquals(1, alex.nextCheckin().updatesSubmitted());
        assertEquals(3, alex.nextCheckin().memberCount());
        assertTrue(alex.nextCheckin().submittedByMe());
        assertEquals(1, alex.lastCheckin().checkinId());
        assertEquals("COMPLETED", alex.lastCheckin().status());
        assertEquals(2, alex.lastCheckin().updatesSubmitted());
        assertEquals(2, alex.unreadNotifications(), "unread, this project, this user only");
        assertNull(alex.openAlerts(), "members do not see alerts");

        DashboardView lead = dashboard.getDashboard(LEAD, 1);
        assertEquals(1L, lead.openAlerts());
        assertTrue(!lead.nextCheckin().submittedByMe());
        assertEquals(1, lead.unreadNotifications());

        List<ActivityWeek> weeks = alex.activityByWeek();
        assertEquals(8, weeks.size());
        LocalDate thisMonday = LocalDate.now(clock).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        assertEquals(thisMonday, weeks.get(7).weekStart());
        assertEquals(thisMonday.minusWeeks(7), weeks.get(0).weekStart());
        assertEquals(1, weeks.get(7).entries(), "this week's status change");
        assertEquals(1, weeks.stream().mapToLong(ActivityWeek::entries).sum() - weeks.get(7).entries(),
                "the 3-week-old entry counts; the 120-day-old one does not");

        List<ActivityItem> recent = alex.recentActivity();
        assertEquals("STATUS_CHANGED", recent.get(0).activityType());
        assertEquals("Alex Smith", recent.get(0).actorName());
        assertEquals("Implement dashboard", recent.get(0).taskTitle());
    }

    @Test
    void dashboardWithNoCheckinsOrActivityStillLoads() {
        execute("INSERT INTO projects (team_id, name, created_by) VALUES (1, 'Empty', 2)");
        DashboardView view = dashboard.getDashboard(LEAD, 2);
        assertNull(view.nextCheckin());
        assertNull(view.lastCheckin());
        assertEquals(0, view.unreadNotifications());
        assertEquals(0L, view.openAlerts());
        assertEquals(8, view.activityByWeek().size());
        assertTrue(view.activityByWeek().stream().allMatch(w -> w.entries() == 0));
        assertEquals(List.of(), view.recentActivity());
    }

    // ---- workload: members see their own row -----------------------------------------------------------------

    @Test
    void membersSeeOnlyTheirOwnWorkloadRowAndLeadsSeeEveryone() {
        WorkloadResult team = workload.getWorkload(LEAD, 1);
        WorkloadResult mine = workload.getMyWorkload(ALEX, 1);
        assertEquals(1, mine.members().size());
        assertEquals(3, mine.members().get(0).userId());
        assertEquals(team.members().stream().filter(m -> m.userId() == 3).findFirst().orElseThrow(), mine.members().get(0));

        assertCode(ErrorCode.FORBIDDEN, () -> workload.getWorkload(ALEX, 1));
        AuthContext outsider = user(99, "Outsider", Map.of(5L, TeamRole.LEAD));
        assertCode(ErrorCode.FORBIDDEN, () -> workload.getMyWorkload(outsider, 1));
    }

    // ---- Testing Plan regression -----------------------------------------------------------------------------

    /** Project 2 with tasks A (Not Started), B (In Progress) and C (Done). */
    private void seedThreeTasks() {
        execute("""
                INSERT INTO projects (team_id, name, created_by) VALUES (1, 'Regression', 2);
                INSERT INTO tasks (project_id, title, effort, status, due_date, created_by) VALUES
                  (2, 'Task A', 'MINOR',    'NOT_STARTED', DATE '2026-11-20', 2),
                  (2, 'Task B', 'HIGH',     'IN_PROGRESS', DATE '2026-11-18', 2),
                  (2, 'Task C', 'MODERATE', 'DONE',        DATE '2026-11-15', 2);
                """);
    }

    private List<String> taskRows() {
        return strings("SELECT t::text FROM tasks t WHERE project_id = 2 ORDER BY task_id");
    }

    private List<String> titles(TaskFilter filter) {
        return tasks.list(ALEX, 2, filter, PageRequest.first()).items().stream().map(Task::title).toList();
    }

    private static TaskFilter filter(TaskStatus status, TaskSort sort, boolean descending) {
        return new TaskFilter(status, null, null, false, false, null, sort, descending);
    }

    @Test
    void reg6_taskFiltersDoNotAlterStoredTaskData() {
        seedThreeTasks();
        List<String> before = taskRows();

        assertEquals(List.of("Task B"), titles(filter(TaskStatus.IN_PROGRESS, null, false)));
        assertEquals(List.of("Task A", "Task B", "Task C").stream().sorted().toList(),
                titles(filter(null, null, false)).stream().sorted().toList(), "clearing the filter shows all three");
        dashboard.getDashboard(ALEX, 2);   // refresh

        assertEquals(before, taskRows(), "no status or field changed");
        assertEquals(3, count("SELECT COUNT(*) FROM tasks WHERE project_id = 2"));
        assertEquals(0, count("SELECT COUNT(*) FROM task_activity a JOIN tasks t USING (task_id) WHERE t.project_id = 2"));
    }

    @Test
    void reg7_dashboardRefreshDoesNotCreateDuplicateActivityRecords() {
        execute("INSERT INTO projects (team_id, name, created_by) VALUES (1, 'Regression', 2)");
        Task a = tasks.create(LEAD, 2, new CreateTaskRequest("Task A", null, null, EffortLevel.MINOR, null));
        List<String> before = strings("SELECT a::text FROM task_activity a ORDER BY created_at, activity_id");
        assertEquals(1, count("SELECT COUNT(*) FROM task_activity WHERE task_id = " + a.taskId() + " AND activity_type = 'TASK_CREATED'"));

        for (int i = 0; i < 5; i++) {
            DashboardView view = dashboard.getDashboard(LEAD, 2);
            List<Long> ids = view.recentActivity().stream().map(ActivityItem::activityId).toList();
            assertEquals(ids.size(), new HashSet<>(ids).size(), "no duplicate entries on the dashboard");
        }
        for (int i = 0; i < 3; i++) {
            tasks.get(ALEX, a.taskId());
            List<ActivityEntry> history = activity.list(ALEX, a.taskId(), PageRequest.first()).items();
            assertEquals(1, history.size());
        }

        assertEquals(before, strings("SELECT a::text FROM task_activity a ORDER BY created_at, activity_id"),
                "same entries, same order");
        assertEquals(a.version(), tasks.get(LEAD, a.taskId()).version(), "Task A is unchanged");
    }

    @Test
    void reg13_sortingTasksDoesNotChangeStoredEffortOrDeadline() {
        seedThreeTasks();
        List<String> before = taskRows();

        assertEquals(List.of("Task C", "Task B", "Task A"), titles(filter(null, TaskSort.dueDate, false)));
        assertEquals(List.of("Task B", "Task C", "Task A"), titles(filter(null, TaskSort.effort, true)));
        assertEquals(List.of("Task C", "Task B", "Task A"), titles(filter(null, null, false)),
                "the system default order is by deadline");

        assertEquals(before, taskRows(), "IDs, efforts and deadlines are unchanged");
    }
}
