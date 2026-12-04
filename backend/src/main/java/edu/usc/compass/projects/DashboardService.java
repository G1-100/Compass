package edu.usc.compass.projects;

import edu.usc.compass.auth.model.AuthContext;
import edu.usc.compass.common.ApiException;
import edu.usc.compass.common.db.Database;
import edu.usc.compass.milestones.MilestoneService;
import edu.usc.compass.projects.dao.DashboardInsightsDao;
import edu.usc.compass.projects.model.ProjectModels.DashboardView;
import edu.usc.compass.teams.model.TeamRole;
import edu.usc.compass.projects.model.ProjectModels.MemberAssignment;
import edu.usc.compass.projects.model.ProjectModels.Project;
import edu.usc.compass.tasks.dao.TaskDao;
import edu.usc.compass.tasks.model.TaskModels.Assignee;
import edu.usc.compass.tasks.model.TaskModels.Task;
import edu.usc.compass.tasks.model.TaskModels.TaskStatus;
import edu.usc.compass.teams.dao.MembershipDao;
import edu.usc.compass.teams.model.TeamModels.Membership;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Read-only dashboard for one project.
 */
public class DashboardService {

    private static final int UPCOMING_DEADLINE_DAYS = 7;
    static final int ACTIVITY_WEEKS = 8;
    static final int RECENT_ACTIVITY = 8;

    private final DashboardInsightsDao insights = new DashboardInsightsDao();

    private static final Comparator<Task> TASK_ORDER =
            Comparator.comparing(
                    Task::dueDate,
                    Comparator.nullsLast(
                            Comparator.<LocalDate>naturalOrder()
                    )
            ).thenComparingLong(Task::taskId);

    private final Database db;
    private final ProjectService projects;
    private final TaskDao taskDao;
    private final MilestoneService milestones;
    private final Clock clock;
    private final MembershipDao membershipDao;

    public DashboardService(
            Database db,
            ProjectService projects,
            TaskDao taskDao,
            MilestoneService milestones,
            Clock clock,
            MembershipDao membershipDao) {

        this.db = db;
        this.projects = projects;
        this.taskDao = taskDao;
        this.milestones = milestones;
        this.clock = clock;
        this.membershipDao = membershipDao;
    }

    /**
     * Team member or system administrator.
     *
     * Progress is completed effort points divided by all effort points.
     * No tasks means null progress, not zero percent.
     *
     * All database reads use the caller's dashboard connection.
     * This method performs no application-data writes.
     */
    public DashboardView getDashboard(AuthContext ctx, long projectId) {
        if (ctx == null) {
            throw ApiException.unauthenticated();
        }

        LocalDate today = LocalDate.now(clock);
        LocalDate deadlineEnd =
                today.plusDays(UPCOMING_DEADLINE_DAYS);

        return db.withConnection(c -> {
            // Checks project existence and VIEW_WORKSPACE permission
            // before loading dashboard details.
            Project project = projects.get(c, ctx, projectId);

            // No pagination: every eligible task contributes to totals.
            List<Task> tasks = taskDao
                    .findAllForProject(c, projectId)
                    .stream()
                    .map(task -> withOverdue(task, today))
                    .sorted(TASK_ORDER)
                    .toList();

            Double progressPercent = calculateProgress(tasks);

            List<Membership> members =
                    membershipDao.findByTeam(c, project.teamId());

            List<MemberAssignment> teamAssignments =
                    calculateAssignments(members, tasks);

            List<Task> upcomingDeadlines = tasks.stream()
                    .filter(task -> task.status() != TaskStatus.DONE)
                    .filter(task -> task.dueDate() != null)
                    .filter(task ->
                            !task.dueDate().isBefore(today)
                                    && !task.dueDate().isAfter(deadlineEnd)
                    )
                    .toList();

            var milestoneViews =
                    milestones.listForProject(c, projectId, today);

            List<Task> myTasks = tasks.stream()
                    .filter(task -> task.assignees().stream()
                            .anyMatch(assignee ->
                                    assignee.userId() == ctx.userId()
                            )
                    )
                    .toList();

            Instant now = Instant.now(clock);
            boolean lead = ctx.isSystemAdmin()
                    || ctx.roleIn(project.teamId()).orElse(null) == TeamRole.LEAD;

            return new DashboardView(
                    project,
                    progressPercent,
                    teamAssignments,
                    upcomingDeadlines,
                    milestoneViews,
                    myTasks,
                    insights.findNextCheckin(c, project.teamId(), ctx.userId(), now).orElse(null),
                    insights.findLastCheckin(c, project.teamId(), ctx.userId(), now).orElse(null),
                    insights.countUnreadNotifications(c, projectId, ctx.userId()),
                    lead ? insights.countOpenAlerts(c, projectId) : null,
                    insights.activityByWeek(c, projectId, today, ACTIVITY_WEEKS),
                    insights.recentActivity(c, projectId, RECENT_ACTIVITY)
            );
        });
    }

    private static Double calculateProgress(List<Task> tasks) {
        if (tasks.isEmpty()) {
            return null;
        }

        long totalPoints = 0;
        long completedPoints = 0;

        for (Task task : tasks) {
            int points = task.effort().points();

            totalPoints += points;

            if (task.status() == TaskStatus.DONE) {
                completedPoints += points;
            }
        }

        return 100.0 * completedPoints / totalPoints;
    }

    /**
     * Includes every current team member, even with no assignments.
     *
     * Each incomplete assigned task contributes its full point value.
     * This is an assignment summary, not allocation-weighted workload.
     */
    private static List<MemberAssignment> calculateAssignments(
            List<Membership> members,
            List<Task> tasks) {

        Map<Long, Integer> taskCounts = new HashMap<>();
        Map<Long, Integer> activePoints = new HashMap<>();

        for (Task task : tasks) {
            if (task.status() == TaskStatus.DONE) {
                continue;
            }

            for (Assignee assignee : task.assignees()) {
                taskCounts.merge(
                        assignee.userId(),
                        1,
                        Integer::sum
                );

                activePoints.merge(
                        assignee.userId(),
                        task.effort().points(),
                        Integer::sum
                );
            }
        }

        return members.stream()
                .map(member -> new MemberAssignment(
                        member.userId(),
                        member.displayName(),
                        taskCounts.getOrDefault(member.userId(), 0),
                        activePoints.getOrDefault(member.userId(), 0)
                ))
                .sorted(
                        Comparator.comparing(
                                MemberAssignment::displayName,
                                String.CASE_INSENSITIVE_ORDER
                        ).thenComparingLong(MemberAssignment::userId)
                )
                .toList();
    }

    /**
     * TaskDao calculates overdue using the database date.
     * Recalculate it using the injected clock for consistent dashboard
     * behavior and deterministic tests. Nothing is saved.
     */
    private static Task withOverdue(Task task, LocalDate today) {
        boolean overdue =
                task.status() != TaskStatus.DONE
                        && task.dueDate() != null
                        && task.dueDate().isBefore(today);

        return new Task(
                task.taskId(),
                task.projectId(),
                task.sprintId(),
                task.title(),
                task.description(),
                task.dueDate(),
                task.effort(),
                task.status(),
                task.suggestionStatus(),
                task.suggestedBy(),
                task.createdBy(),
                task.createdAt(),
                task.updatedAt(),
                task.version(),
                task.assignees(),
                overdue,
                task.lateRisk()
        );
    }
}