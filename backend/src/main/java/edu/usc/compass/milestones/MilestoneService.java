package edu.usc.compass.milestones;

import edu.usc.compass.auth.Permission;
import edu.usc.compass.auth.model.AuthContext;
import edu.usc.compass.common.ApiException;
import edu.usc.compass.common.Validator;
import edu.usc.compass.common.db.Database;
import edu.usc.compass.milestones.MilestoneDtos.CreateMilestoneRequest;
import edu.usc.compass.milestones.MilestoneDtos.ReplaceMilestoneTasksRequest;
import edu.usc.compass.milestones.MilestoneDtos.UpdateMilestoneRequest;
import edu.usc.compass.milestones.dao.MilestoneDao;
import edu.usc.compass.milestones.model.MilestoneModels.LinkedTask;
import edu.usc.compass.milestones.model.MilestoneModels.LinkedTaskRow;
import edu.usc.compass.milestones.model.MilestoneModels.Milestone;
import edu.usc.compass.milestones.model.MilestoneModels.MilestoneProgress;
import edu.usc.compass.milestones.model.MilestoneModels.MilestoneView;
import edu.usc.compass.projects.ProjectService;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** Milestones with progress computed from linked tasks on every load (Detailed Design 3.3). Owner: Siya. */
public class MilestoneService {

    private static final int NAME_MAX = 100;
    private static final int DESCRIPTION_MAX = 2000;

    private final Database db;
    private final MilestoneDao milestoneDao;
    private final MilestoneProgressCalculator calculator;
    private final ProjectService projects;
    private final Clock clock;

    public MilestoneService(Database db, MilestoneDao milestoneDao, MilestoneProgressCalculator calculator,
                            ProjectService projects, Clock clock) {
        this.db = db;
        this.milestoneDao = milestoneDao;
        this.calculator = calculator;
        this.projects = projects;
        this.clock = clock;
    }

    /** GET /api/projects/{projectId}/milestones. Team member. */
    public List<MilestoneView> list(AuthContext ctx, long projectId) {
        return db.withConnection(c -> {
            projects.requirePermission(c, ctx, projectId, Permission.VIEW_WORKSPACE);
            return listForProject(c, projectId, LocalDate.now(clock));
        });
    }

    /**
     * SHARED CONTRACT (dashboard — Solomon, guest view — Ramanjot). All milestones of a project with progress,
     * no permission check (the caller already did one). uses two queries however many milestones there are.
     */
    public List<MilestoneView> listForProject(Connection c, long projectId, LocalDate today) {
        try {
            Map<Long, List<LinkedTaskRow>> linksByMilestone = milestoneDao.findLinkedTaskRowsByProject(c, projectId)
                    .stream()
                    .collect(Collectors.groupingBy(LinkedTaskRow::milestoneId));
            return milestoneDao.findByProject(c, projectId).stream()
                    .map(m -> toView(m, linksByMilestone.getOrDefault(m.milestoneId(), List.of()), today))
                    .toList();
        } catch (SQLException e) {
            throw new IllegalStateException("Database error", e);
        }
    }

    /** POST /api/projects/{projectId}/milestones. Team lead. Linked tasks must belong to the same project. */
    public MilestoneView create(AuthContext ctx, long projectId, CreateMilestoneRequest req) {
        return db.inTransaction(c -> {
            projects.requirePermission(c, ctx, projectId, Permission.MANAGE_MILESTONES);
            validate(req.name(), req.description(), req.targetDate());
            List<Long> taskIds = distinct(req.taskIds());
            requireTasksInProject(c, projectId, taskIds);
            long milestoneId = milestoneDao.insert(c, projectId, req.name().trim(), blankToNull(req.description()),
                    req.targetDate());
            milestoneDao.linkTasks(c, milestoneId, taskIds);
            return loadView(c, milestoneId);
        });
    }

    /** GET /api/milestones/{milestoneId}. Team member. */
    public MilestoneView get(AuthContext ctx, long milestoneId) {
        return db.withConnection(c -> {
            Milestone milestone = requireMilestone(c, milestoneId);
            projects.requirePermission(c, ctx, milestone.projectId(), Permission.VIEW_WORKSPACE);
            return loadView(c, milestone);
        });
    }

    /** PATCH /api/milestones/{milestoneId}. Team lead; version-checked. Fields left null keep their value. */
    public MilestoneView update(AuthContext ctx, long milestoneId, UpdateMilestoneRequest req) {
        return db.inTransaction(c -> {
            Milestone current = requireMilestone(c, milestoneId);
            projects.requirePermission(c, ctx, current.projectId(), Permission.MANAGE_MILESTONES);
            String name = req.name() != null ? req.name() : current.name();
            String description = req.description() != null ? req.description() : current.description();
            LocalDate targetDate = req.targetDate() != null ? req.targetDate() : current.targetDate();
            validate(name, description, targetDate);
            if (!milestoneDao.update(c, milestoneId, name.trim(), blankToNull(description), targetDate, req.version())) {
                throw ApiException.versionConflict(loadView(c, milestoneId));
            }
            return loadView(c, milestoneId);
        });
    }

    /** PUT /api/milestones/{milestoneId}/tasks. Team lead. Tasks must belong to the same project. */
    public MilestoneView replaceTasks(AuthContext ctx, long milestoneId, ReplaceMilestoneTasksRequest req) {
        return db.inTransaction(c -> {
            Milestone milestone = milestoneDao.findForUpdate(c, milestoneId).orElseThrow(ApiException::notFound);
            projects.requirePermission(c, ctx, milestone.projectId(), Permission.MANAGE_MILESTONES);
            new Validator()
                    .check(req.taskIds() != null, "taskIds", "Task IDs are required (send an empty list to unlink all).")
                    .throwIfInvalid();
            if (milestone.version() != req.version()) {
                throw ApiException.versionConflict(loadView(c, milestone));
            }
            List<Long> taskIds = distinct(req.taskIds());
            requireTasksInProject(c, milestone.projectId(), taskIds);
            milestoneDao.replaceLinkedTasks(c, milestoneId, taskIds);
            return loadView(c, milestoneId);
        });
    }

    /** DELETE /api/milestones/{milestoneId}. Team lead. Linked tasks are kept. */
    public void delete(AuthContext ctx, long milestoneId) {
        db.inTransaction(c -> {
            Milestone milestone = requireMilestone(c, milestoneId);
            projects.requirePermission(c, ctx, milestone.projectId(), Permission.MANAGE_MILESTONES);
            milestoneDao.delete(c, milestoneId);
            return null;
        });
    }

    // ---- helpers ----------------------------------------------------------

    private void validate(String name, String description, LocalDate targetDate) {
        new Validator()
                .lengthBetween("name", name, 1, NAME_MAX)
                .maxLength("description", description, DESCRIPTION_MAX)
                .required("targetDate", targetDate)
                .throwIfInvalid();
    }

    private void requireTasksInProject(Connection c, long projectId, List<Long> taskIds) throws SQLException {
        if (!taskIds.isEmpty() && milestoneDao.findTaskIdsInProject(c, projectId, taskIds).size() != taskIds.size()) {
            throw ApiException.validation("taskIds", "Every linked task must belong to this project.");
        }
    }

    private Milestone requireMilestone(Connection c, long milestoneId) throws SQLException {
        return milestoneDao.findById(c, milestoneId).orElseThrow(ApiException::notFound);
    }

    private MilestoneView loadView(Connection c, long milestoneId) throws SQLException {
        return loadView(c, requireMilestone(c, milestoneId));
    }

    private MilestoneView loadView(Connection c, Milestone milestone) throws SQLException {
        List<LinkedTask> linkedTasks = milestoneDao.findLinkedTasks(c, milestone.milestoneId());
        MilestoneProgress progress = calculator.calculate(milestone.targetDate(), linkedTasks, LocalDate.now(clock));
        return new MilestoneView(milestone, progress, milestoneDao.findLinkedTaskIds(c, milestone.milestoneId()));
    }

    private MilestoneView toView(Milestone milestone, List<LinkedTaskRow> links, LocalDate today) {
        List<LinkedTask> linkedTasks = links.stream().map(row -> new LinkedTask(row.effort(), row.status())).toList();
        List<Long> linkedTaskIds = links.stream().map(LinkedTaskRow::taskId).toList();
        return new MilestoneView(milestone, calculator.calculate(milestone.targetDate(), linkedTasks, today), linkedTaskIds);
    }

    private static List<Long> distinct(List<Long> taskIds) {
        return taskIds == null ? List.of() : taskIds.stream().distinct().toList();
    }

    private static String blankToNull(String text) {
        return text == null || text.isBlank() ? null : text.trim();
    }
}
